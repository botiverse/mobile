package build.raft.app

import build.raft.app.resources.*
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadAttachmentCommentsDialogState
import build.raft.app.thread.ThreadImageAttachmentContent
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
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.compat.ui.raftImeAwareBottomPadding
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ThreadAttachmentCommentAnchor
import build.raft.app.data.ThreadAttachmentCommentDraft
import build.raft.app.data.ThreadAttachmentCommentItem
import build.raft.app.data.messageTextBesideAttachments
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.app.markdown.raftTextDirection
import build.raft.app.markdown.toComposeLayoutDirection
import build.raft.app.markdown.toComposeTextDirection
import build.raft.app.model.Attachment
import build.raft.app.model.MemberKind
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCloseButton
import build.raft.designsystem.components.LocalRaftBarButtons
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftMessageImageDimensions
import build.raft.designsystem.components.RaftMessageImageGallery
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiDimensionTokens
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.rememberRaftKeyboardDismiss
import androidx.compose.foundation.shape.CircleShape

// web AttachmentCommentsPanel (packages/web/src/components/message/AttachmentCommentsPanel.tsx):
// a raft-ui PanelHeader over a `line-seam`, the comments as message rows in a `px-3 py-2`
// list, and the compact composer docked under one seam with `p-3` around it.
// The translucent lines (`line-seam`, `line-hairline`) are drawn pre-composited on the opaque
// surface under them, so they come out as the browser blends them (rounded, not truncated).
private val CommentsEdge = 12.dp
private val CommentsListPaddingVertical = 8.dp
// raft-ui `MessageItem`: `px-2 py-timeline-row` under a `timeline-turn`.
private val CommentRowPaddingHorizontal = 8.dp
private val CommentRowPaddingTop = 12.dp
private val CommentRowPaddingBottom = 4.dp
// raft-ui `Composer`: 12 above the input, 8 under the toolbar, 12 at the sides (the input
// itself is inset 2 more), 8 between the input and the toolbar.
private val CommentComposerPaddingTop = 12.dp
private val CommentComposerPaddingBottom = 8.dp
private val CommentComposerInputInset = 2.dp
private val CommentComposerGap = 8.dp
private val CommentComposerInputMinHeight = 24.dp
private val CommentComposerInputMaxHeight = 120.dp
private val CommentChipIconSize = 12.dp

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
    /** A comment's attached image was tapped: open the enlarged image lightbox without losing the preview. */
    onOpenCommentImage: ((comment: ThreadAttachmentCommentItem, images: List<RaftThreadAttachmentItem>, index: Int) -> Unit)? = null,
    /** The viewer's drafts on a video (slock#19524): among the comments; null where there are none (not a video, an older server). */
    drafts: RaftAttachmentCommentDraftsState? = null,
    /** A draft tapped, or its Edit: back into the box. */
    onOpenDraft: ((ThreadAttachmentCommentDraft) -> Unit)? = null,
    onDeleteDraft: ((ThreadAttachmentCommentDraft) -> Unit)? = null,
    /** The box's Add image (slock#19510); null where the box takes no images. */
    onAddImage: (() -> Unit)? = null,
    onRemoveImage: ((localId: String) -> Unit)? = null,
    /** The system navigation bar under the panel; the box stays above it, or above the open keyboard that covers it. */
    bottomSafeArea: Dp = 0.dp,
) {
    RaftDesignSystemTheme {
        val colors = RaftTheme.colors
        val dismissKeyboard = rememberRaftKeyboardDismiss()
        val composerFocused = remember { BooleanArray(1) }
        Column(
            modifier =
                modifier
                    .background(colors.layerCanvas)
                    .raftImeAwareBottomPadding(baseBottomPadding = 0.dp, bottomSafeArea = bottomSafeArea)
        ) {
            AttachmentCommentsHeader(
                filename = state.attachment.name,
                onClose =
                    onClose?.let { close ->
                        {
                            dismissKeyboard()
                            close()
                        }
                    },
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .raftDismissKeyboardOnScroll(isFocused = { composerFocused[0] })
            ) {
                AttachmentCommentsList(
                    state = state,
                    onRetry = onRetry,
                    onAnchorJump = onAnchorJump,
                    onOpenCommentImage = onOpenCommentImage,
                    drafts = drafts,
                    onOpenDraft = onOpenDraft,
                    onDeleteDraft = onDeleteDraft,
                )
            }
            AttachmentCommentsDock(
                state = state,
                onDraftChange = onDraftChange,
                onSend = onSend,
                onClearAnchor = onClearAnchor,
                busy = drafts?.sending == true,
                onAddImage = onAddImage,
                onRemoveImage = onRemoveImage,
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
                    RaftHeaderStackedLines(
                        modifier = Modifier.weight(1f),
                        gap = 2.dp,
                        secondary = { metaText(Modifier) },
                    ) {
                        titleText(Modifier)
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
    onAnchorJump: ((ThreadAttachmentCommentAnchor) -> Unit)?,
    onOpenCommentImage: ((comment: ThreadAttachmentCommentItem, images: List<RaftThreadAttachmentItem>, index: Int) -> Unit)?,
    drafts: RaftAttachmentCommentDraftsState?,
    onOpenDraft: ((ThreadAttachmentCommentDraft) -> Unit)?,
    onDeleteDraft: ((ThreadAttachmentCommentDraft) -> Unit)?,
) {
    val colors = RaftTheme.colors
    val comments = state.page?.comments.orEmpty()
    val rows = remember(comments, drafts?.drafts) { attachmentCommentRows(comments, drafts?.drafts.orEmpty()) }
    // A draft opens only where the viewer can comment: there is no box to open it in otherwise.
    val canComment = state.page?.viewer?.canComment != false
    when {
        // The drafts come in with the comments: later, they would slide in among them (slock#19534).
        attachmentCommentsListLoading(state, drafts) ->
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
        rows.isEmpty() ->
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
                    )
            ) {
                items(rows.size, key = { rows[it].key }) { index ->
                    when (val row = rows[index]) {
                        is RaftAttachmentCommentRow.Comment ->
                            AttachmentCommentItemRow(
                                comment = row.comment,
                                onAnchorJump = onAnchorJump,
                                onOpenCommentImage = onOpenCommentImage,
                            )
                        is RaftAttachmentCommentRow.Draft ->
                            AttachmentCommentDraftItemRow(
                                draft = row.draft,
                                editing = row.draft.id == drafts?.editingId,
                                busy = drafts?.sending == true,
                                onOpen = onOpenDraft?.takeIf { canComment }?.let { open -> { open(row.draft) } },
                                onDelete = { onDeleteDraft?.invoke(row.draft) },
                                onAnchorJump = onAnchorJump,
                            )
                    }
                }
            }
    }
}

/**
 * A comment, or a draft of one, as a message row (web `MessageItem`): the 35dp avatar in its gutter,
 * then the sender's name with [headerEnd] after it, and [content] under them.
 */
@Composable
internal fun AttachmentCommentRow(
    avatar: @Composable (Modifier) -> Unit,
    name: String,
    headerEnd: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
    /** The name takes the line, so [headerEnd] sits at its far end. */
    nameFillsLine: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(
                    start = CommentRowPaddingHorizontal,
                    top = CommentRowPaddingTop,
                    end = CommentRowPaddingHorizontal,
                    bottom = CommentRowPaddingBottom
                ),
        horizontalArrangement = Arrangement.spacedBy(RaftUiDimensionTokens.Compact.avatarColumnGap)
    ) {
        avatar(Modifier.size(RaftAvatarSize.Md.edge).testTag(AttachmentCommentAvatarTestTag))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 1.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RaftText(
                    text = name,
                    style = RaftTheme.typography.subhead.copy(fontWeight = FontWeight.Bold).withRaftTextRendering(),
                    color = RaftTheme.colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = nameFillsLine).alignByBaseline()
                )
                headerEnd()
            }
            content()
        }
    }
}

@Composable
private fun AttachmentCommentItemRow(
    comment: ThreadAttachmentCommentItem,
    onAnchorJump: ((ThreadAttachmentCommentAnchor) -> Unit)?,
    onOpenCommentImage: ((comment: ThreadAttachmentCommentItem, images: List<RaftThreadAttachmentItem>, index: Int) -> Unit)?,
) {
    val colors = RaftTheme.colors
    val agent = comment.senderType == "agent"
    AttachmentCommentRow(
        // web AttachmentCommentsPanel: AvatarSlot `type` by sender. A person's photo or built
        // pixel avatar, an agent's face; with none (or a failed image) the robot / placeholder.
        avatar = { avatarModifier ->
            RaftAppAvatarSticker(
                kind = if (agent) RaftAvatarKind.Agent else RaftAvatarKind.Human,
                avatarWireValue = comment.senderAvatarUrl,
                label = comment.senderName,
                size = RaftAvatarSize.Md,
                modifier = avatarModifier,
                cacheSubject = raftMemberAvatarCacheSubject(if (agent) MemberKind.Agent else MemberKind.Human, comment.senderId),
            )
        },
        name = comment.senderName.ifBlank { stringResource(Res.string.thread_comments_unknown_author) },
        headerEnd = {
            val time = rememberRaftMessageTimeFormat().format(comment.createdAt, currentRaftEffectiveDateTimeContext())
            if (time != null) {
                RaftText(
                    text = time,
                    style = RaftTheme.typography.monoMeta.withRaftTextRendering(),
                    color = colors.foregroundHint,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline().testTag(AttachmentCommentTimeTestTag)
                )
            }
        },
    ) {
        // Only a comment pinned to a spot gets a chip: the head already names the file.
        comment.anchorLabel?.takeIf { it.isNotBlank() }?.let { label ->
            val jumpAnchor = comment.anchor?.takeIf { onAnchorJump != null }
            AttachmentCommentChip(
                icon = RaftLucideIconName.MapPin,
                label = label,
                onClick = jumpAnchor?.let { anchor -> { onAnchorJump?.invoke(anchor) } },
                onClickLabel = stringResource(Res.string.thread_comments_jump_to_location),
                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
            )
        }
        val commentImages = remember(comment.attachments) { comment.displayableCommentImages() }
        val displayBody = remember(comment.content, commentImages.size) {
            attachmentCommentDisplayBody(comment.content, commentImages.size)
        }
        if (displayBody != null) {
            RaftMarkdownBody(
                body = displayBody,
                // Web AttachmentCommentsPanel: MessageItemBody text-body + MarkdownContent (16/24 400).
                textStyle = RaftType.Body.copy(color = colors.foreground),
                modifier = Modifier.padding(top = 4.dp),
                minInlineLineHeight = RaftTheme.typography.body.lineHeight
            )
        }
        if (commentImages.isNotEmpty()) {
            AttachmentCommentImages(
                images = commentImages,
                onOpenImage =
                    onOpenCommentImage?.let { open ->
                        { index -> open(comment, commentImages, index) }
                    },
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

/** The place a comment points at: web `ReferenceChip variant="muted"`, on `inactive-soft` with a `foreground-muted` icon. */
@Composable
internal fun AttachmentCommentChip(
    icon: RaftLucideIconName,
    label: String,
    onRemove: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Chip)
    Row(
        modifier =
            modifier
                .clip(shape)
                .background(colors.inactiveSoft, shape)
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
        RaftLucideIcon(icon, modifier = Modifier.size(CommentChipIconSize), color = raftArgbHex(colors.foregroundMuted))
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
    busy: Boolean = false,
    onAddImage: (() -> Unit)? = null,
    onRemoveImage: ((String) -> Unit)? = null,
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
            // The comment's images sit above its box, as in the message composer (slock#19530).
            AttachmentCommentComposerImages(
                images = state.composerImages,
                enabled = !state.sending && !busy,
                onRemove = { localId -> onRemoveImage?.invoke(localId) },
            )
            AttachmentCommentComposer(
                state = state,
                onDraftChange = onDraftChange,
                onSend = onSend,
                busy = busy,
                onAddImage = onAddImage,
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
    busy: Boolean = false,
    onAddImage: (() -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Container)
    val enabled = state.status == "loaded" && !state.sending && !busy
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AttachmentCommentComposerTestTag)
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
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (onAddImage != null) {
                // web ComposerAttachButtons: Add image, while the comment has room for one more.
                val addImageLabel = stringResource(Res.string.thread_comments_add_image)
                RaftIconButton(
                    onClick = onAddImage,
                    tooltip = addImageLabel,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Md,
                    enabled = enabled && state.composerImages.size < AttachmentCommentComposerMaxImages,
                    modifier = Modifier.testTag(AttachmentCommentAddImageTestTag),
                ) {
                    val ink = LocalRaftContentColor.current
                    RaftLucideIcon(RaftLucideIconName.ImagePlus, modifier = Modifier.size(18.dp), color = raftArgbHex(ink))
                }
            }
            Box(Modifier.weight(1f))
            val sendLabel = stringResource(Res.string.common_send)
            RaftIconButton(
                onClick = onSend,
                tooltip = sendLabel,
                variant = RaftButtonVariant.Primary,
                size = RaftIconButtonSize.Md,
                enabled = enabled && state.canSendBox,
                loading = state.sending,
                loadingLabel = stringResource(Res.string.thread_comments_sending)
            ) {
                val ink = LocalRaftContentColor.current
                RaftLucideIcon(RaftLucideIconName.Send, modifier = Modifier.size(18.dp), color = raftArgbHex(ink))
            }
        }
    }
}

internal const val ATTACHMENT_COMMENT_MAX_IMAGES = 4
internal const val AttachmentCommentImagesTestTag = "attachment-comment-images"
internal const val AttachmentCommentAvatarTestTag = "attachment-comment-avatar"
internal const val AttachmentCommentTimeTestTag = "attachment-comment-time"
internal const val AttachmentCommentAddImageTestTag = "attachment-comment-add-image"
internal const val AttachmentCommentComposerTestTag = "attachment-comment-composer"

/**
 * Displayable comment images, matching server/web `slock#19510`: non-SVG `image/` MIME types
 * (or generic binary MIME with a non-SVG image filename extension), never SVG or arbitrary files.
 */
internal fun Attachment.isDisplayableAttachmentCommentImage(): Boolean {
    if (id.value.trim().isEmpty()) return false
    val mime = mimeType.substringBefore(';').trim().lowercase()
    if (mime.startsWith("image/svg")) return false
    if (mime.startsWith("image/")) return true
    if (mime.isEmpty() || mime == "application/octet-stream") {
        val ext =
            name
                .substringBefore('?')
                .substringBefore('#')
                .substringAfterLast('.', missingDelimiterValue = "")
                .lowercase()
        return ext != "svg" && raftFilePreviewIsImageAttachment(fileName = name, mimeType = "")
    }
    return false
}

internal fun Attachment.toCommentImageAttachmentItem(): RaftThreadAttachmentItem =
    RaftThreadAttachmentItem(
        id = id.value.trim(),
        name = name,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        sizeLabel = sizeLabel,
        thumbnailUrl = thumbnailUrl,
        commentCount = commentCount,
        width = width,
        height = height,
        rasterPreviewUrl = rasterPreviewUrl,
        hasThumbnail = hasThumbnail,
        presentation = presentation,
        sticker = sticker,
        videoEncoding = videoEncoding,
    )

/**
 * The displayable images of an attachment comment, deduplicated by id and capped at
 * [ATTACHMENT_COMMENT_MAX_IMAGES] (4, matching `slock#19510`).
 */
internal fun ThreadAttachmentCommentItem.displayableCommentImages(): List<RaftThreadAttachmentItem> =
    attachments
        .asSequence()
        .filter { it.isDisplayableAttachmentCommentImage() }
        .distinctBy { it.id.value.trim() }
        .take(ATTACHMENT_COMMENT_MAX_IMAGES)
        .map { it.toCommentImageAttachmentItem() }
        .toList()

/**
 * Words rendered above a comment's images (`slock#19510` `AttachmentCommentsPanel.tsx`):
 * suppresses stored attachments-only placeholders (`"[1 attachment]"`, `"[1 个附件]"`, ...) when
 * displayable images are shown, and returns null when blank so image-only comments render without
 * redundant placeholder text or an empty body block.
 */
internal fun attachmentCommentDisplayBody(content: String, displayableImageCount: Int): String? =
    messageTextBesideAttachments(content, displayableImageCount).takeIf { it.isNotBlank() }

/** Builds the enlarged image lightbox request for tapping [index] in a comment's [images]. */
internal fun attachmentCommentImageLightboxRequest(
    comment: ThreadAttachmentCommentItem,
    images: List<RaftThreadAttachmentItem>,
    index: Int,
    inlineImageUrlLookup: (String) -> String? = { null },
): RaftImageLightboxRequest? {
    if (images.isEmpty()) return null
    val clampedIndex = index.coerceIn(0, images.lastIndex)
    return RaftImageLightboxRequest(
        items =
            images.map { image ->
                RaftImageLightboxItem(
                    attachment = image,
                    senderName = comment.senderName,
                    timeLabel = comment.createdAt,
                    inlinePlaceholderUrl = inlineImageUrlLookup(image.id)?.trim()?.takeIf { it.isNotBlank() },
                )
            },
        index = clampedIndex,
    )
}

/**
 * The images of a comment on an attachment (up to 4, `slock#19510` `AttachmentCommentImages.tsx`):
 * reuses [RaftMessageImageGallery] and [ThreadImageAttachmentContent] so thumbnails, batch
 * authenticated URL fallback, animated GIF/WebP playback, and error placeholders match the timeline.
 */
@Composable
internal fun AttachmentCommentImages(
    images: List<RaftThreadAttachmentItem>,
    onOpenImage: ((index: Int) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (images.isEmpty()) return
    val dimensions =
        remember(images) {
            images.map { RaftMessageImageDimensions(width = it.width, height = it.height) }
        }
    RaftMessageImageGallery(
        images = dimensions,
        modifier = modifier.testTag(AttachmentCommentImagesTestTag),
        onClick = onOpenImage,
        onClickLabel = { index -> images[index].name },
    ) { layout ->
        ThreadImageAttachmentContent(
            attachment = images[layout.index],
            fit = layout.fit,
        )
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
