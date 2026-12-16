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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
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
import build.raft.app.data.isMessageUiSnapshotOmitted
import build.raft.app.data.messageUiChartDomain
import build.raft.app.data.messageUiSourceHashOf
import build.raft.app.data.peekResolvedMessageUiFromMetadata
import build.raft.app.data.resolveMessageUiFromMetadata
import build.raft.app.model.ServerId
import build.raft.app.raftArgbHex
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCheckbox
import build.raft.designsystem.components.RaftCodeBlock
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftMessageEmbed
import build.raft.designsystem.components.RaftMessageEmbedContent
import build.raft.designsystem.components.RaftMessageEmbedDefaults
import build.raft.designsystem.components.RaftMeter
import build.raft.designsystem.components.RaftMeterSize
import build.raft.designsystem.components.RaftProgressBar
import build.raft.designsystem.components.RaftProgressBarSize
import build.raft.designsystem.components.RaftRadio
import build.raft.designsystem.components.RaftSelectTrigger
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextFieldSize
import build.raft.designsystem.components.RaftTextarea
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftScrollbar
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.theme.RaftTypography
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import build.raft.designsystem.tokens.RaftUiThemeColors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

internal fun messageUiTableCellTestTag(row: Int, col: Int): String =
    "thread_message_ui_table_cell_${row}_$col"

private val MessageUiMaxViewHeight: Dp = 420.dp
private val MessageUiStaticProgressWidth: Dp = 140.dp
private val MessageUiStaticInputWidth: Dp = 160.dp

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
 * - When [LocalThreadMessageGenUiEnabled] is `false`, returns immediately without reading metadata
 *   or emitting any layout nodes; flipping the flag off dynamically tears down any mounted view.
 * - Warm cache hits ([peekResolvedMessageUiFromMetadata]) render on frame 0 without flicker during
 *   scrolling; cold-cache misses parse and L5-validate on `Dispatchers.Default` off the UI thread.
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
    if (!hasMessageUiMetadata(metadata)) return
    val metadataHost = LocalThreadMessageActionMetadataHost.current
    val snapshotOmitted = isMessageUiSnapshotOmitted(metadata)
    val expectedSourceHash = remember(metadata, snapshotOmitted) {
        if (snapshotOmitted) messageUiSourceHashOf(metadata) else null
    }
    val effectiveMetadata =
        if (!snapshotOmitted) {
            metadata
        } else {
            val cachedFetched = remember(metadataHost, messageId, expectedSourceHash) {
                metadataHost?.peekMessageUiMetadata(messageId, expectedSourceHash)
            }
            val fetched by produceState<Map<String, String>?>(
                initialValue = cachedFetched,
                key1 = metadataHost,
                key2 = messageId,
                key3 = expectedSourceHash,
            ) {
                if (value == null && metadataHost != null) {
                    val (reached, liveMeta) = metadataHost.fetchMessageUiMetadata(messageId, expectedSourceHash)
                    if (reached) {
                        value = liveMeta
                    }
                }
            }
            cachedFetched ?: fetched ?: return
        }
    val cached = remember(effectiveMetadata) { peekResolvedMessageUiFromMetadata(effectiveMetadata) }
    val asyncResolved by produceState<ResolvedMessageUi?>(initialValue = cached, key1 = effectiveMetadata) {
        if (value == null) {
            value = withContext(Dispatchers.Default) { resolveMessageUiFromMetadata(effectiveMetadata) }
        }
    }
    val resolved = cached ?: asyncResolved ?: return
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
        is ResolvedMessageUi.Ready -> {
            val rootNode = resolved.tree.root
            key("$messageId:${resolved.metadata.sourceHash}") {
                MessageUiFrame(
                    agentName = agentName,
                    source = resolved.metadata.source,
                    hasInteractiveEvents = resolved.tree.hasInteractiveEvents,
                    modifier = modifier.threadMessageInlineControl(role = "message_ui"),
                ) {
                    MessageUiSnapshotView(
                        root = rootNode,
                        onOpenUrl = onOpenUrl,
                    )
                }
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
            val paddingDp = node.style.paddingDp
            val padModifier =
                if (paddingDp != null && paddingDp > 0f) Modifier.padding(paddingDp.dp) else Modifier
            val controlProps = node.controlProps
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
                    val gapDp = node.style.gapDp ?: 6f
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
                            verticalArrangement = Arrangement.spacedBy(gapDp.dp),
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
                    val gapDp = node.style.gapDp ?: 4f
                    Column(
                        modifier = padModifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(gapDp.dp),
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
                    if (node.children.all(::isPureInlineNode)) {
                        MessageUiInlineGroupView(
                            nodes = listOf(node),
                            baseStyle = styledBase,
                            baseColor = baseColor,
                            onOpenUrl = onOpenUrl,
                            modifier = padModifier,
                        )
                    } else {
                        val href = node.safeHttpsHref
                        val blockModifier =
                            if (href != null) {
                                padModifier.raftClickable(role = Role.Button, onClick = { onOpenUrl(href) })
                            } else {
                                padModifier
                            }
                        Box(modifier = blockModifier) {
                            MessageUiChildrenLayout(
                                children = node.children,
                                style = node.style,
                                defaultGapDp = 4f,
                                baseStyle = styledBase,
                                baseColor = if (href != null) RaftTheme.colors.foregroundLink else baseColor,
                                onOpenUrl = onOpenUrl,
                            )
                        }
                    }
                }
                MessageUiHtmlTag.Button -> {
                    MessageUiStaticButtonView(node, modifier = padModifier)
                }
                MessageUiHtmlTag.Input -> {
                    MessageUiStaticInputView(controlProps, modifier = padModifier)
                }
                MessageUiHtmlTag.Textarea -> {
                    MessageUiStaticTextareaView(node, modifier = padModifier)
                }
                MessageUiHtmlTag.Select -> {
                    MessageUiStaticSelectView(node, modifier = padModifier)
                }
                MessageUiHtmlTag.Progress -> {
                    val fraction = controlProps?.progressFraction ?: 0f
                    MessageUiStaticProgressView(fraction = fraction, modifier = padModifier)
                }
                MessageUiHtmlTag.Meter -> {
                    val fraction = controlProps?.progressFraction ?: 0f
                    MessageUiStaticMeterView(fraction = fraction, modifier = padModifier)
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
    val flexDir = style.flexDirection
    val isHorizontalFlex =
        style.display == MessageUiLayoutDisplay.Flex &&
            flexDir != MessageUiFlexDirection.Column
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

    // Group consecutive inline children into ONE AnnotatedString + ONE RaftText so sentences
    // containing `<a>`, `<code>`, `<strong>`, `<em>`, etc. wrap naturally without mid-line breaks.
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

/**
 * Renders a contiguous inline run (`text`, `span`, `strong`/`b`, `em`/`i`, `code`, `kbd`, `s`/`del`,
 * `u`, `mark`, `small`, `sub`, `sup`, `q`, `abbr`, `time`, `br`, and `<a>`) as a SINGLE
 * [AnnotatedString] in a SINGLE [RaftText].
 *
 * - Rule C (`https`-only links): valid `https://` `<a>` elements attach a [LinkAnnotation.Clickable]
 *   with [TextLinkStyles] (`colors.foregroundLink` + underline) invoking [onOpenUrl]; non-`https`
 *   `<a>` elements (`javascript:`, `data:`, `http://`, relative, missing `href`) have
 *   `safeHttpsHref == null` and append plain literal text with NO [LinkAnnotation].
 */
@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiInlineGroupView(
    nodes: List<ValidatedMessageUiNode>,
    baseStyle: TextStyle,
    baseColor: Color,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val currentOnOpenUrl by rememberUpdatedState(onOpenUrl)
    val annotated =
        remember(nodes, colors, typography) {
            buildAnnotatedString {
                nodes.forEach { node ->
                    appendInlineNode(
                        node = node,
                        typography = typography,
                        colors = colors,
                        openUrl = { url -> currentOnOpenUrl(url) },
                    )
                }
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
}

@OptIn(RaftCoreInternalApi::class)
private fun AnnotatedString.Builder.appendInlineNode(
    node: ValidatedMessageUiNode,
    typography: RaftTypography,
    colors: RaftUiThemeColors,
    openUrl: (String) -> Unit,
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
            if (node.tag == MessageUiHtmlTag.A) {
                val href = node.safeHttpsHref
                val extraSpan = spanStyleForInlineTag(node, typography, colors)
                val appendChildren: AnnotatedString.Builder.() -> Unit = {
                    if (node.children.isEmpty()) {
                        val fallbackText = collectPlainText(node)
                        if (fallbackText.isNotEmpty()) append(fallbackText)
                    } else {
                        node.children.forEach { appendInlineNode(it, typography, colors, openUrl) }
                    }
                }
                if (href != null) {
                    val linkSpan =
                        SpanStyle(
                            color = colors.foregroundLink,
                            textDecoration = TextDecoration.Underline,
                        ).let { base -> if (extraSpan != null) base.merge(extraSpan) else base }
                    withLink(
                        LinkAnnotation.Clickable(
                            tag = href,
                            styles = TextLinkStyles(style = linkSpan),
                            linkInteractionListener = { openUrl(href) },
                        ),
                    ) {
                        appendChildren()
                    }
                } else if (extraSpan != null) {
                    withStyle(extraSpan) { appendChildren() }
                } else {
                    appendChildren()
                }
                return
            }
            val isInlineQuote = node.tag == MessageUiHtmlTag.Q
            val span = spanStyleForInlineTag(node, typography, colors)
            if (span != null) {
                withStyle(span) {
                    if (isInlineQuote) append("“")
                    node.children.forEach { appendInlineNode(it, typography, colors, openUrl) }
                    if (isInlineQuote) append("”")
                }
            } else {
                if (isInlineQuote) append("“")
                node.children.forEach { appendInlineNode(it, typography, colors, openUrl) }
                if (isInlineQuote) append("”")
            }
        }
    }
}

@OptIn(RaftCoreInternalApi::class)
private fun spanStyleForInlineTag(
    element: ValidatedMessageUiNode.Element,
    typography: RaftTypography,
    colors: RaftUiThemeColors,
): SpanStyle? {
    val style = element.style
    val monoFamily = typography.monoCode.fontFamily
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
                fontSize = typography.monoCode.fontSize,
                background = colors.fillMuted,
            )
        MessageUiHtmlTag.Mark ->
            SpanStyle(
                background = colors.selection,
                color = colors.selectionForeground,
            )
        MessageUiHtmlTag.Small ->
            SpanStyle(fontSize = typography.caption.fontSize)
        MessageUiHtmlTag.Sub ->
            SpanStyle(fontSize = typography.label.fontSize, baselineShift = BaselineShift.Subscript)
        MessageUiHtmlTag.Sup ->
            SpanStyle(fontSize = typography.label.fontSize, baselineShift = BaselineShift.Superscript)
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
    val gapDp = element.style.gapDp ?: 4f
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(gapDp.dp),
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

private class TableGridGeometry {
    var colWidths: IntArray = IntArray(0)
    var rowHeights: IntArray = IntArray(0)
    var hairlinePx: Int = 1
}

/**
 * Shared-column-width table layout (`<table>` / `<thead>` / `<tbody>` / `<tfoot>` / `<tr>` / `<th>` / `<td>`):
 * - Measures shared column widths across ALL rows first (clamped to `[72.dp, 240.dp]`, expanding
 *   proportionally when narrower than the container, scrolling horizontally when wider).
 * - Places every row's cells at the exact same column X offsets and draws continuous row fills and
 *   vertical/horizontal hairlines so columns never drift across rows.
 */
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
        if (columnCount > 0 && rows.isNotEmpty()) {
            val rowCount = rows.size
            val geometry = remember(rows, columnCount) { TableGridGeometry() }
            val headerFill = colors.fillSubtle
            val bodyFill = colors.layerCard
            val hairlineColor = colors.lineHairline

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .raftScrollbar(horizontalScroll)
                        .horizontalScroll(horizontalScroll),
                propagateMinConstraints = true,
            ) {
                Layout(
                    modifier =
                        Modifier
                            .clip(shape)
                            .border(RaftStroke.Hairline, hairlineColor, shape),
                    content = {
                        // Index 0: full-table background & continuous row/column hairline layer.
                        Box(
                            Modifier.drawBehind {
                                val colWidths = geometry.colWidths
                                val rowHeights = geometry.rowHeights
                                val strokePx = geometry.hairlinePx.toFloat()
                                if (colWidths.isEmpty() || rowHeights.isEmpty()) return@drawBehind

                                var y = 0f
                                for (r in rowHeights.indices) {
                                    val h = rowHeights[r].toFloat()
                                    val isHeaderRow = rows.getOrNull(r)?.isHeader == true
                                    drawRect(
                                        color = if (isHeaderRow) headerFill else bodyFill,
                                        topLeft = Offset(0f, y),
                                        size = Size(size.width, h),
                                    )
                                    y += h
                                    if (r < rowHeights.lastIndex) {
                                        drawRect(
                                            color = hairlineColor,
                                            topLeft = Offset(0f, y),
                                            size = Size(size.width, strokePx),
                                        )
                                        y += strokePx
                                    }
                                }

                                var x = 0f
                                for (c in 0 until colWidths.lastIndex) {
                                    x += colWidths[c].toFloat()
                                    drawRect(
                                        color = hairlineColor,
                                        topLeft = Offset(x, 0f),
                                        size = Size(strokePx, size.height),
                                    )
                                    x += strokePx
                                }
                            },
                        )

                        // Indices 1 .. rowCount * columnCount: cells in row-major order.
                        for (rowIndex in 0 until rowCount) {
                            val row = rows[rowIndex]
                            for (colIndex in 0 until columnCount) {
                                val cell = row.cells.getOrNull(colIndex)
                                val isHeaderCell = row.isHeader || cell?.tag == MessageUiHtmlTag.Th
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 6.dp)
                                            .testTag(messageUiTableCellTestTag(rowIndex, colIndex)),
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
                            }
                        }
                    },
                ) { measurables, constraints ->
                    val backgroundMeasurable = measurables[0]
                    val cellMeasurables = measurables.subList(1, measurables.size)
                    val minColPx = 72.dp.roundToPx()
                    val maxColPx = 240.dp.roundToPx()
                    val hairlinePx = max(1, RaftStroke.Hairline.roundToPx())

                    val baseWidths =
                        IntArray(columnCount) { col ->
                            var widest = minColPx
                            for (row in 0 until rowCount) {
                                val m = cellMeasurables[row * columnCount + col]
                                val intrinsic =
                                    runCatching { m.maxIntrinsicWidth(Constraints.Infinity) }
                                        .getOrDefault(maxColPx)
                                if (intrinsic > widest) widest = intrinsic
                            }
                            widest.coerceIn(minColPx, maxColPx)
                        }

                    val totalDividersPx = hairlinePx * (columnCount - 1).coerceAtLeast(0)
                    val minContentTargetPx = (constraints.minWidth - totalDividersPx).coerceAtLeast(0)
                    val baseSum = baseWidths.sum()
                    val colWidths =
                        if (baseSum in 1 until minContentTargetPx) {
                            var runningExact = 0.0
                            var prevEdge = 0
                            IntArray(columnCount) { col ->
                                runningExact += baseWidths[col].toDouble() * minContentTargetPx.toDouble() / baseSum.toDouble()
                                val nextEdge = (runningExact + 0.5).toInt()
                                (nextEdge - prevEdge).also { prevEdge = nextEdge }
                            }
                        } else {
                            baseWidths
                        }

                    val cellPlaceables =
                        cellMeasurables.mapIndexed { index, measurable ->
                            val col = index % columnCount
                            measurable.measure(Constraints.fixedWidth(colWidths[col]))
                        }
                    val rowHeights =
                        IntArray(rowCount) { row ->
                            var tallest = 0
                            for (col in 0 until columnCount) {
                                val h = cellPlaceables[row * columnCount + col].height
                                if (h > tallest) tallest = h
                            }
                            tallest
                        }

                    val tableWidth = colWidths.sum() + totalDividersPx
                    val tableHeight = rowHeights.sum() + hairlinePx * (rowCount - 1).coerceAtLeast(0)
                    geometry.colWidths = colWidths
                    geometry.rowHeights = rowHeights
                    geometry.hairlinePx = hairlinePx

                    val backgroundPlaceable = backgroundMeasurable.measure(Constraints.fixed(tableWidth, tableHeight))
                    layout(tableWidth, tableHeight) {
                        backgroundPlaceable.placeRelative(0, 0)
                        var y = 0
                        for (row in 0 until rowCount) {
                            var x = 0
                            for (col in 0 until columnCount) {
                                cellPlaceables[row * columnCount + col].placeRelative(x, y)
                                x += colWidths[col] + hairlinePx
                            }
                            y += rowHeights[row] + hairlinePx
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// Design System First-Frame Static Controls (`RaftButton`, `RaftCheckbox`, `RaftRadio`, etc.)
// ============================================================================

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiStaticButtonView(
    button: ValidatedMessageUiNode.Element,
    modifier: Modifier = Modifier,
) {
    val label = remember(button) { collectPlainText(button).trim() }
    RaftButton(
        text = label,
        onClick = {},
        variant = RaftButtonVariant.Default,
        size = RaftButtonSize.Md,
        enabled = false,
        modifier = modifier,
    )
}

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiStaticInputView(
    props: MessageUiControlProps?,
    modifier: Modifier = Modifier,
) {
    val type = props?.inputType.orEmpty()
    if (type == "hidden") return
    val checked = props?.checked == true
    val value = props?.value
    val placeholder = props?.placeholder
    when (type) {
        "checkbox" -> {
            RaftCheckbox(
                checked = checked,
                onCheckedChange = null,
                enabled = false,
                modifier = modifier,
            )
        }
        "radio" -> {
            RaftRadio(
                selected = checked,
                onClick = null,
                enabled = false,
                modifier = modifier,
            )
        }
        "range" -> {
            val fraction = props?.progressFraction ?: 0.5f
            MessageUiStaticProgressView(
                fraction = fraction,
                modifier = modifier,
            )
        }
        "button", "submit", "reset" -> {
            RaftButton(
                text = value.orEmpty(),
                onClick = {},
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Md,
                enabled = false,
                modifier = modifier,
            )
        }
        else -> {
            RaftTextField(
                value = value.orEmpty(),
                onValueChange = {},
                placeholder = placeholder,
                enabled = false,
                size = RaftTextFieldSize.Md,
                modifier = modifier.width(MessageUiStaticInputWidth),
            )
        }
    }
}

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiStaticTextareaView(
    textarea: ValidatedMessageUiNode.Element,
    modifier: Modifier = Modifier,
) {
    val cp = textarea.controlProps
    val propValue = cp?.value
    val childText = remember(textarea) { collectPlainText(textarea) }.takeIf { it.isNotEmpty() }
    val resolvedValue = propValue ?: childText
    val placeholder = cp?.placeholder
    RaftTextarea(
        value = resolvedValue.orEmpty(),
        onValueChange = {},
        placeholder = placeholder,
        enabled = false,
        minHeight = 64.dp,
        modifier = modifier,
    )
}

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiStaticSelectView(
    select: ValidatedMessageUiNode.Element,
    modifier: Modifier = Modifier,
) {
    val (selectedLabel, optionLabels) =
        remember(select) {
            val options =
                select.children.filterIsInstance<ValidatedMessageUiNode.Element>()
                    .filter { it.tag == MessageUiHtmlTag.Option }
            val labels = options.map { collectPlainText(it).trim() }.filter { it.isNotEmpty() }
            val desiredValue = select.controlProps?.value
            val chosen =
                options.firstOrNull { it.controlProps?.selected == true }
                    ?: desiredValue?.let { target ->
                        options.firstOrNull { opt ->
                            val optVal = opt.controlProps?.value ?: collectPlainText(opt).trim()
                            optVal == target
                        }
                    }
                    ?: options.firstOrNull()
            val chosenText = chosen?.let { collectPlainText(it).trim() }.orEmpty()
            chosenText to labels
        }
    RaftSelectTrigger(
        value = selectedLabel.takeIf { it.isNotEmpty() },
        onClick = {},
        enabled = false,
        fit = true,
        fitLabels = optionLabels,
        modifier = modifier,
    )
}

@Composable
private fun MessageUiStaticProgressView(
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    RaftProgressBar(
        value = fraction.coerceIn(0f, 1f),
        size = RaftProgressBarSize.Md,
        animated = false,
        modifier = modifier.width(MessageUiStaticProgressWidth),
    )
}

@Composable
private fun MessageUiStaticMeterView(
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    RaftMeter(
        used = clamped * 100f,
        max = 100f,
        valueText = "${(clamped * 100f).roundToInt()}%",
        showValue = false,
        size = RaftMeterSize.Md,
        modifier = modifier.width(MessageUiStaticProgressWidth),
    )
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

/**
 * Series hues matching web `MessageUiChart.tsx` `SERIES_COLORS` (`--palette-lavender-600`,
 * `--palette-orange-600`, `--palette-pink-500`, `--palette-yellow-600`, `--palette-cyan-500`,
 * `--palette-red-500`), verified in `tools/design-tokens/chrome-oracle.json` as theme-invariant
 * palette steps selected by the data-viz contrast & color-vision check (>= 3:1 against dark
 * `layer-card` `#242422` and protan/deutan-separable, paired with a multi-series legend).
 */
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
            // Matches web `MessageUiChart.tsx:286` & `chartContract.ts:78-79`: interpolates the
            // author-facing diagnostic `reason` into `message.messageUi.chart.invalid` (`{reason}`).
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
    val tickStyle = typography.monoMeta
    val xLabelStyle = typography.caption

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
    val title = spec.title
    val yLabel = spec.yLabel
    val a11yDescription = if (title != null) "$title. $summary" else summary

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (title != null) {
            RaftText(
                text = title,
                style = typography.callout.copy(fontWeight = FontWeight.SemiBold),
                color = colors.foreground,
            )
        }
        if (yLabel != null) {
            RaftText(
                text = yLabel,
                style = typography.caption,
                color = colors.foreground,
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
            val span = (domain.high - domain.low).takeIf { it.isFinite() && it > 0.0 } ?: 1.0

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
                            val value = one.values.getOrNull(row) ?: return@forEachIndexed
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
                                val v = one.values.getOrNull(row)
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
                                val firstRow = runRows.firstOrNull()
                                if (firstRow != null) {
                                    val firstPt = points[firstRow]
                                    if (firstPt != null) {
                                        val areaPath =
                                            Path().apply {
                                                moveTo(firstPt.x, firstPt.y)
                                                for (i in 1 until runRows.size) {
                                                    val pt = points[runRows[i]] ?: continue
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
                                    }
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
                                if (one.values.getOrNull(row) == null) continue
                                drawCircle(color = cardSurfaceColor, radius = pointRadiusPx + pointRingPx / 2f, center = pt)
                                drawCircle(color = color, radius = pointRadiusPx, center = pt)
                            }
                        }

                        if (spec.stacked) {
                            for (row in 0 until rows) {
                                floors[row] += one.values.getOrNull(row) ?: 0.0
                            }
                        }
                    }
                }
            }

            // Y-axis tick labels aligned to each grid line (`fill-foreground` in web `MessageUiChart.tsx`).
            domain.ticks.forEachIndexed { index, tick ->
                val yDp = (yDpOf(tick) - 8f).coerceAtLeast(0f)
                Box(
                    modifier =
                        Modifier
                            .width((leftDp - 6f).coerceAtLeast(16f).dp)
                            .offset { IntOffset(0, yDp.dp.roundToPx()) }
                            .clearAndSetSemantics {},
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    RaftText(
                        text = tickLabels.getOrElse(index) { "" },
                        style = tickStyle,
                        color = colors.foreground,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            // X-axis sampled category labels along the bottom strip (`fill-foreground` in web `MessageUiChart.tsx`).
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
                            color = colors.foreground,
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
    if (!value.isFinite() || abs(value) >= 1e16) return value.toString()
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
    val tail = keys.lastOrNull().orEmpty()
    val lang = localeTag.lowercase()
    return when {
        lang.startsWith("zh") || lang.startsWith("ja") -> keys.joinToString("、")
        lang.startsWith("es") ->
            if (keys.size == 2) "${keys[0]} y ${keys[1]}" else "${keys.dropLast(1).joinToString(", ")} y $tail"
        lang.startsWith("pt") ->
            if (keys.size == 2) "${keys[0]} e ${keys[1]}" else "${keys.dropLast(1).joinToString(", ")} e $tail"
        lang.startsWith("ru") ->
            if (keys.size == 2) "${keys[0]} и ${keys[1]}" else "${keys.dropLast(1).joinToString(", ")} и $tail"
        lang.startsWith("ko") -> keys.joinToString(", ")
        else ->
            if (keys.size == 2) "${keys[0]} and ${keys[1]}" else "${keys.dropLast(1).joinToString(", ")}, and $tail"
    }
}
