package build.raft.app

import build.raft.app.resources.*
import build.raft.app.thread.ThreadAttachmentCommentsDialogState
import build.raft.app.thread.attachmentCommentsVisibleErrorMessage
import build.raft.app.thread.icon
import build.raft.app.thread.key
import build.raft.app.thread.threadAttachmentCommentBlockedCopy
import build.raft.app.thread.threadUserFacingErrorLabels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.compat.ui.raftImeAwareBottomPadding
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ThreadAttachmentCommentAnchor
import build.raft.app.data.ThreadAttachmentCommentItem
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.app.markdown.raftTextDirection
import build.raft.app.markdown.toComposeLayoutDirection
import build.raft.app.markdown.toComposeTextDirection
import build.raft.app.model.MemberKind
import build.raft.app.model.formatRaftTimestampLabel
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCloseButton
import build.raft.designsystem.components.LocalRaftBarButtons
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.components.raftClickable
import androidx.compose.foundation.shape.CircleShape

// web AttachmentCommentsPanel (packages/web/src/components/message/AttachmentCommentsPanel.tsx):
// a raft-ui PanelHeader over a `line-seam`, the comment cards in a `px-3 py-2`
// list with `gap-3`, and the compact composer docked under one seam with `p-3` around it.
// The translucent lines (`line-seam`, `line-hairline`) are drawn pre-composited on the opaque
// surface under them, so they come out as the browser blends them (rounded, not truncated).
private val CommentsEdge = 12.dp
private val CommentsListPaddingVertical = 8.dp
private val CommentsCardGap = 12.dp
private val CommentCardPaddingVertical = 10.dp
private val CommentAvatarSize = 19.dp
// `pr-6` on the card's author row keeps the time clear of the card's corner control.
private val CommentAuthorRowEndPadding = 24.dp
private val CommentStackGap = 4.dp
// raft-ui `Composer`: 12 above the input, 8 under the toolbar, 12 at the sides (the input
// itself is inset 2 more), 8 between the input and the toolbar.
private val CommentComposerPaddingTop = 12.dp
private val CommentComposerPaddingBottom = 8.dp
private val CommentComposerInputInset = 2.dp
private val CommentComposerGap = 8.dp
private val CommentComposerInputMinHeight = 24.dp
private val CommentComposerInputMaxHeight = 120.dp
private val CommentChipIconSize = 12.dp
// On the web the card's anchor chip is `inline-flex`, so it sits on a line box whose strut
// reaches below the chip's baseline; the body starts that much lower than the `mt-1` alone.
private val CommentChipLineBoxDescent = (8f / 3f).dp

/**
 * The attachment comments panel: the web `AttachmentCommentsPanel` on a phone. [onClose] adds
 * the header's ghost close button (the web sheet's toggle sits in the same place); without it
 * the header is the title alone. The list takes the height left by the header and composer, so
 * give [modifier] a bounded height.
 */
@Composable
internal fun RaftAttachmentCommentsPanel(
    state: ThreadAttachmentCommentsDialogState,
    onDraftChange: (TextFieldValue) -> Unit,
    onRetry: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    onClearAnchor: (() -> Unit)? = null,
    /** A comment's anchor chip was tapped: jump the open preview there (a video seeks to its timestamp). */
    onAnchorJump: ((ThreadAttachmentCommentAnchor) -> Unit)? = null,
) {
    RaftDesignSystemTheme {
        val colors = RaftTheme.colors
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        val composerFocused = remember { BooleanArray(1) }
        val dismissKeyboardOnDrag =
            remember(focusManager, keyboardController, composerFocused) {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (composerFocused[0] && source == NestedScrollSource.UserInput && available.y != 0f) {
                            composerFocused[0] = false
                            focusManager.clearFocus(force = true)
                            keyboardController?.hide()
                        }
                        return Offset.Zero
                    }
                }
            }
        Column(
            modifier =
                modifier
                    .background(colors.layerCanvas)
                    .raftImeAwareBottomPadding(baseBottomPadding = 0.dp, bottomSafeArea = 0.dp)
        ) {
            AttachmentCommentsHeader(
                filename = state.attachment.name,
                onClose =
                    onClose?.let { close ->
                        {
                            focusManager.clearFocus(force = true)
                            keyboardController?.hide()
                            close()
                        }
                    },
            )
            Box(modifier = Modifier.fillMaxWidth().weight(1f).nestedScroll(dismissKeyboardOnDrag)) {
                AttachmentCommentsList(state = state, onRetry = onRetry, onAnchorJump = onAnchorJump)
            }
            AttachmentCommentsDock(
                state = state,
                onDraftChange = onDraftChange,
                onSend = onSend,
                onClearAnchor = onClearAnchor,
                modifier = Modifier.onFocusChanged { composerFocused[0] = it.hasFocus },
            )
        }
    }
}

@Composable
private fun AttachmentCommentsHeader(filename: String, onClose: (() -> Unit)?) {
    val colors = RaftTheme.colors
    val controls = RaftTheme.controls
    val title = stringResource(Res.string.thread_comments_title)
    // web AttachmentCommentsPanel: raft-ui PanelHeader, `header-height` (56 on a phone, 48 by touch
    // from 744pt, 44 with a mouse) over a `line-seam`. PanelTitle "Comments", the file name as its
    // PanelMeta: under the title on a phone, after it on its line when wide (panel.md § Anatomy).
    Column(modifier = Modifier.fillMaxWidth()) {
        // The head's × is a bar button: 28dp under a mouse or trackpad, 44dp by touch (sizing v12).
        CompositionLocalProvider(LocalRaftBarButtons provides true) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(controls.headHeight - RaftStroke.Hairline)
                        .padding(start = 16.dp, end = if (onClose != null) controls.barEdgeInset else 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val titleText: @Composable (Modifier) -> Unit = { titleModifier ->
                    RaftText(
                        text = title,
                        modifier = titleModifier.semantics { heading() },
                        style = RaftTheme.typography.headline,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val metaText: @Composable (Modifier) -> Unit = { metaModifier ->
                    // raft-ui PanelMeta: text-caption in foreground-hint.
                    RaftText(
                        text = filename,
                        modifier = metaModifier,
                        style = RaftTheme.typography.caption,
                        color = colors.foregroundHint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (RaftTheme.scale == RaftScale.Wide) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(RaftPanelHeadInlineMetaGap)
                    ) {
                        // The title keeps its room; the meta gives way first.
                        titleText(Modifier.alignByBaseline())
                        metaText(Modifier.weight(1f).alignByBaseline())
                    }
                } else {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        titleText(Modifier)
                        metaText(Modifier)
                    }
                }
                if (onClose != null) {
                    RaftCloseButton(onClick = onClose, label = stringResource(Res.string.common_close))
                }
            }
        }
        Box(Modifier.fillMaxWidth().heightIn(min = RaftStroke.Hairline, max = RaftStroke.Hairline).background(colors.lineSeam.compositeOver(colors.layerCanvas)))
    }
}

@Composable
private fun AttachmentCommentsList(
    state: ThreadAttachmentCommentsDialogState,
    onRetry: () -> Unit,
    onAnchorJump: ((ThreadAttachmentCommentAnchor) -> Unit)?
) {
    val colors = RaftTheme.colors
    val comments = state.page?.comments.orEmpty().inAttachmentCommentAnchorOrder()
    when {
        state.status == "loading" ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                RaftSpinner(size = RaftSpinnerSize.Md)
            }
        state.status == "error" -> {
            val labels = threadUserFacingErrorLabels()
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = CommentsEdge, vertical = CommentsListPaddingVertical),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                RaftText(
                    text =
                        attachmentCommentsVisibleErrorMessage(
                            errorCode = state.errorCode,
                            serverMessage = state.errorServerMessage,
                            labels = labels,
                            genericMessage = stringResource(Res.string.thread_comments_load_failed)
                        ),
                    style = RaftTheme.typography.footnote.withRaftTextRendering(),
                    color = colors.foregroundMuted
                )
                RaftTraceIdNote(state.errorTraceId)
                build.raft.designsystem.components.RaftButton(
                    text = stringResource(Res.string.common_retry),
                    onClick = onRetry
                )
            }
        }
        comments.isEmpty() ->
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = CommentsEdge, vertical = CommentsListPaddingVertical)) {
                RaftText(
                    text = stringResource(Res.string.thread_comments_empty_hint, state.attachment.name),
                    style = RaftTheme.typography.footnote.withRaftTextRendering(),
                    color = colors.foregroundMuted,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp)
                )
            }
        else ->
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding =
                    androidx.compose.foundation.layout.PaddingValues(
                        horizontal = CommentsEdge,
                        vertical = CommentsListPaddingVertical
                    ),
                verticalArrangement = Arrangement.spacedBy(CommentsCardGap)
            ) {
                items(comments.size, key = { comments[it].id }) { index ->
                    AttachmentCommentCard(
                        comment = comments[index],
                        filename = state.attachment.name,
                        onAnchorJump = onAnchorJump
                    )
                }
            }
    }
}

@Composable
private fun AttachmentCommentCard(
    comment: ThreadAttachmentCommentItem,
    filename: String,
    onAnchorJump: ((ThreadAttachmentCommentAnchor) -> Unit)?
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Container)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.layerCard, shape)
                .border(RaftStroke.Hairline, colors.lineHairline.compositeOver(colors.layerCard), shape)
                .padding(
                    horizontal = CommentsEdge + RaftStroke.Hairline,
                    vertical = CommentCardPaddingVertical + RaftStroke.Hairline
                ),
        verticalArrangement = Arrangement.spacedBy(CommentStackGap)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = CommentAuthorRowEndPadding),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val agent = comment.senderType == "agent"
            // web AttachmentCommentsPanel: AvatarSlot `type` by sender. A person's photo or built
            // pixel avatar, an agent's face; with none (or a failed image) the robot / placeholder.
            RaftAppAvatarSticker(
                kind = if (agent) RaftAvatarKind.Agent else RaftAvatarKind.Human,
                avatarWireValue = comment.senderAvatarUrl,
                label = comment.senderName,
                size = RaftAvatarSize.Xs,
                modifier = Modifier.size(CommentAvatarSize),
                cacheSubject = raftMemberAvatarCacheSubject(if (agent) MemberKind.Agent else MemberKind.Human, comment.senderId),
            )
            RaftText(
                text = comment.senderName.ifBlank { stringResource(Res.string.thread_comments_unknown_author) },
                style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold).withRaftTextRendering(),
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            val time = formatRaftTimestampLabel(comment.createdAt, currentRaftEffectiveDateTimeContext())
            if (time.isNotBlank()) {
                RaftText(
                    text = time,
                    style = RaftTheme.typography.monoMeta.withRaftTextRendering(),
                    color = colors.foregroundHint,
                    maxLines = 1
                )
            }
        }
        val jumpAnchor = comment.anchor?.takeIf { onAnchorJump != null }
        AttachmentCommentChip(
            icon = if (comment.anchorLabel.isNullOrBlank()) RaftLucideIconName.FileText else RaftLucideIconName.MapPin,
            label = comment.anchorLabel?.takeIf { it.isNotBlank() } ?: filename,
            onClick = jumpAnchor?.let { anchor -> { onAnchorJump?.invoke(anchor) } },
            onClickLabel = stringResource(Res.string.thread_comments_jump_to_location)
        )
        RaftMarkdownBody(
            body = comment.content,
            // Web AttachmentCommentsPanel: MessageItemBody text-body + MarkdownContent (16/24 400).
            textStyle = RaftType.Body.copy(color = colors.foreground),
            modifier = Modifier.padding(top = CommentChipLineBoxDescent),
            minInlineLineHeight = RaftTheme.typography.body.lineHeight
        )
    }
}

/** raft-ui chip on `fill-muted`: `rounded-chip px-1.5 py-0.5 text-caption font-semibold`. */
@Composable
private fun AttachmentCommentChip(
    icon: RaftLucideIconName,
    label: String,
    onRemove: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Chip)
    Row(
        modifier =
            Modifier
                .clip(shape)
                .background(colors.fillMuted, shape)
                .then(
                    if (onClick != null) {
                        Modifier.raftClickable(onClick = onClick, onClickLabel = onClickLabel, shape = shape)
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RaftLucideIcon(icon, modifier = Modifier.size(CommentChipIconSize), color = raftArgbHex(colors.foreground))
        RaftText(
            text = label,
            style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold).withRaftTextRendering(),
            color = colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (onRemove != null) {
            val removeLabel = stringResource(Res.string.common_close)
            Box(
                modifier =
                    Modifier
                        .size(CommentChipIconSize)
                        .semantics { contentDescription = removeLabel }
                        .raftClickable(onClick = onRemove, shape = CircleShape)
            ) {
                RaftLucideIcon(
                    RaftLucideIconName.X,
                    modifier = Modifier.size(CommentChipIconSize),
                    color = raftArgbHex(colors.foregroundMuted)
                )
            }
        }
    }
}

@Composable
private fun AttachmentCommentsDock(
    state: ThreadAttachmentCommentsDialogState,
    onDraftChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    onClearAnchor: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val viewer = state.page?.viewer
    val canComment = viewer?.canComment ?: true
    Column(modifier = modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().heightIn(min = RaftStroke.Hairline, max = RaftStroke.Hairline).background(colors.lineSeam.compositeOver(colors.layerCanvas)))
        Column(
            modifier = Modifier.fillMaxWidth().padding(CommentsEdge),
            verticalArrangement = Arrangement.spacedBy(CommentComposerGap)
        ) {
            if (!canComment) {
                RaftText(
                    text = threadAttachmentCommentBlockedCopy(viewer?.reason),
                    style = RaftTheme.typography.footnote.withRaftTextRendering(),
                    color = colors.foregroundHint,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                )
                return@Column
            }
            val anchor = state.pendingAnchorLabel?.takeIf { it.isNotBlank() }
            val quote = state.pendingQuoteLabel?.takeIf { it.isNotBlank() }
            if (anchor != null || quote != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    anchor?.let {
                        AttachmentCommentChip(icon = RaftLucideIconName.MapPin, label = it, onRemove = onClearAnchor)
                    }
                    quote?.let {
                        AttachmentCommentChip(
                            icon = RaftLucideIconName.MessageSquarePlus,
                            label = stringResource(Res.string.thread_comments_quote, it)
                        )
                    }
                }
            }
            AttachmentCommentComposer(
                state = state,
                onDraftChange = onDraftChange,
                onSend = onSend
            )
            state.errorCode?.takeIf { state.status != "error" && it.isNotBlank() }?.let { code ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    RaftText(
                        text =
                            attachmentCommentsVisibleErrorMessage(
                                errorCode = code,
                                serverMessage = state.errorServerMessage,
                                labels = threadUserFacingErrorLabels(),
                                genericMessage = stringResource(Res.string.common_error)
                            ),
                        style = RaftTheme.typography.caption.withRaftTextRendering(),
                        color = colors.dangerStrong,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    RaftTraceIdNote(state.errorTraceId)
                }
            }
        }
    }
}

/** raft-ui `Composer` in its compact form: the input over a toolbar holding only the send button. */
@Composable
private fun AttachmentCommentComposer(
    state: ThreadAttachmentCommentsDialogState,
    onDraftChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Container)
    val enabled = state.status == "loaded" && !state.sending
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(colors.layerCard, shape)
                .border(RaftStroke.Hairline, colors.lineField, shape)
                .padding(
                    start = CommentsEdge + RaftStroke.Hairline,
                    top = CommentComposerPaddingTop + RaftStroke.Hairline,
                    end = CommentsEdge + RaftStroke.Hairline,
                    bottom = CommentComposerPaddingBottom + RaftStroke.Hairline
                ),
        verticalArrangement = Arrangement.spacedBy(CommentComposerGap)
    ) {
        val commentDirection = remember(state.draft.text) { raftTextDirection(state.draft.text) }
        val commentLayoutDirection = commentDirection.toComposeLayoutDirection(LocalLayoutDirection.current)
        CompositionLocalProvider(LocalLayoutDirection provides commentLayoutDirection) {
            TextField(
                value = state.draft,
                placeholder = stringResource(Res.string.thread_comments_composer_placeholder, state.attachment.name),
                autoFocus = false,
                onValueChange = onDraftChange,
                enabled = enabled,
                // CSS wraps greedily (a break after `-` included); Compose's default paragraph
                // strategy would re-balance the lines instead. Use the common `LineBreak.Simple`
                // preset: the Strategy/Strictness/WordBreak constructor is Android-only and breaks
                // the iOS (Kotlin/Native) compile of commonMain.
                textStyle =
                    RaftType.Input.copy(
                        color = if (enabled) colors.foreground else colors.foregroundDisabled,
                        lineBreak = LineBreak.Simple,
                        textDirection = commentDirection.toComposeTextDirection(),
                    ),
                placeholderColor = colors.foregroundHint,
                cursorBrush = SolidColor(colors.foreground),
                maxLines = 5,
                imeActionRequested = false,
                contentAlignment = Alignment.TopStart,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CommentComposerInputInset)
                        .heightIn(min = CommentComposerInputMinHeight, max = CommentComposerInputMaxHeight)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            val sendLabel = stringResource(Res.string.common_send)
            RaftIconButton(
                onClick = onSend,
                tooltip = sendLabel,
                variant = RaftButtonVariant.Primary,
                size = RaftIconButtonSize.Md,
                enabled = enabled && state.draft.text.isNotBlank(),
                loading = state.sending,
                loadingLabel = stringResource(Res.string.thread_comments_sending)
            ) {
                val ink = LocalRaftContentColor.current
                RaftLucideIcon(RaftLucideIconName.Send, modifier = Modifier.size(18.dp), color = raftArgbHex(ink))
            }
        }
    }
}

/**
 * web panel order (`anchorOrderKey`): comments without a position on top, then by position in the
 * file; mobile places video timestamps (by time). Stable, so equal keys keep the server order.
 */
internal fun List<ThreadAttachmentCommentItem>.inAttachmentCommentAnchorOrder(): List<ThreadAttachmentCommentItem> =
    sortedBy { comment ->
        when (val anchor = comment.anchor) {
            is ThreadAttachmentCommentAnchor.VideoTimestamp -> anchor.timeSeconds
            null -> Double.NEGATIVE_INFINITY
        }
    }
