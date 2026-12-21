package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.PlatformFile
import build.raft.app.data.ThreadAttachmentCommentAnchor
import build.raft.app.data.ThreadAttachmentCommentDraft
import build.raft.app.data.ThreadAttachmentCommentDraftInput
import build.raft.app.data.ThreadAttachmentCommentDraftSendResult
import build.raft.app.data.ThreadApiResult
import build.raft.app.data.isAttachmentCommentDraftGone
import build.raft.app.data.toThreadAttachmentCommentsFailureProjection
import build.raft.app.data.ThreadAttachmentCommentItem
import build.raft.app.data.label
import build.raft.app.data.messageTextBesideAttachments
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.app.model.Attachment
import build.raft.app.resources.*
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadAttachmentCommentComposerImage
import build.raft.app.thread.ThreadAttachmentCommentsDialogState
import build.raft.app.thread.ThreadImageAttachmentContent
import build.raft.app.thread.clearAttachmentCommentsError
import build.raft.app.thread.threadComposerMessageBodyForSend
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftComposerAttachment
import build.raft.designsystem.components.RaftComposerAttachmentGap
import build.raft.designsystem.components.RaftComposerAttachmentImage
import build.raft.designsystem.components.RaftComposerAttachmentOverlay
import build.raft.designsystem.components.RaftComposerAttachmentPhase
import build.raft.designsystem.components.RaftComposerAttachmentRemove
import build.raft.designsystem.components.RaftComposerAttachmentRemoveOverhang
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftMessageImageFit
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Drafts of comments on a video, and images in a comment's box, on a phone (web slock#19524 /
// #19530 / #19534 and the composer half of #19510; server slock#19516). The web phone form
// (`AttachmentCommentsPanel` `phone`, `attachmentPreviewChrome`):
// - no Save draft button and no row above the box: closing the comments keeps the box's words as
//   a draft, and a status line under the video ("2 unsent drafts", Send) sends them as one batch;
// - a draft shows among the comments, as the comment it will be ("Draft · only you see it"); a tap
//   puts it back in the box (what the box held is saved first), Edit and Delete beside it;
//   deleting one with images asks first (its uploads go with it), one without has Undo;
// - the comments wait for the drafts' first read, so the drafts don't slide in among them.
// Drafts are a video's only (web `drafts={videoComments ? drafts : undefined}`). The 24px between
// the web's drafts row and the box's images (#19531) has no counterpart: a phone has no such row.

/** The most images one comment carries (shared `ATTACHMENT_COMMENT_MAX_IMAGES`). */
internal const val AttachmentCommentComposerMaxImages = ATTACHMENT_COMMENT_MAX_IMAGES

/**
 * The viewer's drafts on the open video (web `useAttachmentCommentDrafts`). [drafts] is null until
 * they load, and on a server without drafts ([meansNoAttachmentCommentDrafts]). [answered]: the first read had its answer, so
 * the comments list stops waiting for it. [editingId]: the draft that is back in the box.
 */
internal data class RaftAttachmentCommentDraftsState(
    val drafts: List<ThreadAttachmentCommentDraft>? = null,
    val answered: Boolean = false,
    val loadFailed: Boolean = false,
    val sending: Boolean = false,
    val sendFailed: Boolean = false,
    val editingId: String? = null,
) {
    val count: Int get() = drafts?.size ?: 0

    /** The drafts loaded: the box keeps its words as a draft when it closes. */
    val supported: Boolean get() = drafts != null

    val editing: ThreadAttachmentCommentDraft? get() = editingId?.let { id -> drafts?.firstOrNull { it.id == id } }
}

/** A read answered: the list, in the order they are shown and sent. */
internal fun RaftAttachmentCommentDraftsState.withLoadedDrafts(list: List<ThreadAttachmentCommentDraft>): RaftAttachmentCommentDraftsState {
    val ordered = list.inAttachmentCommentDraftSendOrder()
    return copy(
        drafts = ordered,
        answered = true,
        loadFailed = false,
        // It was about these: none left, nothing failed.
        sendFailed = sendFailed && ordered.isNotEmpty(),
        editingId = editingId?.takeIf { id -> ordered.any { it.id == id } },
    )
}

/**
 * A read failed. A server without drafts ([unsupported]: one before slock#19516) has no drafts and
 * nothing to retry: the drafts stay hidden and the box posts comments as before. Otherwise a first
 * read that failed says so; a later one leaves the drafts shown.
 */
internal fun RaftAttachmentCommentDraftsState.withDraftsLoadFailed(unsupported: Boolean): RaftAttachmentCommentDraftsState =
    copy(answered = true, loadFailed = !unsupported && drafts == null)

/**
 * The drafts read says this server has no drafts: no such route (404, 405, 501), or an answer
 * that isn't the drafts list (a page, another shape). A dropped connection or a 5xx is not that.
 */
internal fun ThreadApiResult.Failure.meansNoAttachmentCommentDrafts(): Boolean =
    code == 404 || code == 405 || code == 501 || contractCode != null

/** A draft saved: in its place, or added, in send order. */
internal fun RaftAttachmentCommentDraftsState.withSavedDraft(saved: ThreadAttachmentCommentDraft): RaftAttachmentCommentDraftsState {
    val current = drafts.orEmpty()
    val next =
        if (current.any { it.id == saved.id }) current.map { if (it.id == saved.id) saved else it } else current + saved
    return copy(drafts = next.inAttachmentCommentDraftSendOrder())
}

/** [ids] went (posted, deleted): out of the list, and out of the box's edit. */
internal fun RaftAttachmentCommentDraftsState.withoutDrafts(ids: Collection<String>): RaftAttachmentCommentDraftsState {
    if (ids.isEmpty()) return this
    val next = drafts?.filterNot { it.id in ids }
    return copy(
        drafts = next,
        sendFailed = sendFailed && !next.isNullOrEmpty(),
        editingId = editingId?.takeUnless { it in ids },
    )
}

/** The order drafts are shown and sent in (server `inSendOrder`): without a time first, then by time, then as made. */
internal fun List<ThreadAttachmentCommentDraft>.inAttachmentCommentDraftSendOrder(): List<ThreadAttachmentCommentDraft> =
    sortedWith(compareBy<ThreadAttachmentCommentDraft>({ it.anchor.videoTimeOrStart() }, { it.createdAt }))

private fun ThreadAttachmentCommentAnchor?.videoTimeOrStart(): Double =
    when (this) {
        is ThreadAttachmentCommentAnchor.VideoTimestamp -> timeSeconds
        null -> -1.0
    }

/** A row of the comments list: a comment, or one of the viewer's drafts as the comment it will be. */
internal sealed interface RaftAttachmentCommentRow {
    val key: String

    data class Comment(val comment: ThreadAttachmentCommentItem) : RaftAttachmentCommentRow {
        override val key: String get() = comment.id
    }

    data class Draft(val draft: ThreadAttachmentCommentDraft) : RaftAttachmentCommentRow {
        override val key: String get() = "draft:${draft.id}"
    }
}

/**
 * The comments and the drafts in the list's one order (web `AttachmentCommentsPanel` `visible`):
 * those without a place on top, then by time. Stable: a draft follows the comments at its time.
 */
internal fun attachmentCommentRows(
    comments: List<ThreadAttachmentCommentItem>,
    drafts: List<ThreadAttachmentCommentDraft>,
): List<RaftAttachmentCommentRow> =
    (comments.map { RaftAttachmentCommentRow.Comment(it) } + drafts.map { RaftAttachmentCommentRow.Draft(it) })
        .sortedBy { row ->
            when (row) {
                is RaftAttachmentCommentRow.Comment -> row.comment.anchor
                is RaftAttachmentCommentRow.Draft -> row.draft.anchor
            }.let { anchor ->
                when (anchor) {
                    is ThreadAttachmentCommentAnchor.VideoTimestamp -> anchor.timeSeconds
                    null -> Double.NEGATIVE_INFINITY
                }
            }
        }

/** The list waits for the drafts' first read as well as the comments (slock#19534). */
internal fun attachmentCommentsListLoading(
    state: ThreadAttachmentCommentsDialogState,
    drafts: RaftAttachmentCommentDraftsState?,
): Boolean = state.status == "loading" || (drafts != null && !drafts.answered)

/** A draft's words, without the placeholder an image-only one is stored with. */
internal val ThreadAttachmentCommentDraft.boxText: String
    get() = messageTextBesideAttachments(content, images.size)

/** Nothing in the box: no words and no images. */
internal val ThreadAttachmentCommentsDialogState.boxIsEmpty: Boolean
    get() = draft.text.isBlank() && composerImages.isEmpty()

/** The box's uploaded images' ids, in order. */
internal val ThreadAttachmentCommentsDialogState.readyImageIds: List<String>
    get() = composerImages.mapNotNull { it.attachmentId }

internal val ThreadAttachmentCommentsDialogState.hasUploadingImages: Boolean
    get() = composerImages.any { it.uploading }

/** Send can go: words or a ready image, none still uploading, none failed. */
internal val ThreadAttachmentCommentsDialogState.canSendBox: Boolean
    get() =
        (draft.text.isNotBlank() || readyImageIds.isNotEmpty()) &&
            composerImages.none { it.uploading || it.failed }

/** The words a comment or draft is posted with: an image-only one carries the stored placeholder. */
internal fun ThreadAttachmentCommentsDialogState.boxContent(imageCount: Int = readyImageIds.size): String =
    threadComposerMessageBodyForSend(draft.text, imageCount)

/** What the box saves as a draft. An edit keeps whom its draft mentions. */
internal fun ThreadAttachmentCommentsDialogState.draftInput(editing: ThreadAttachmentCommentDraft?): ThreadAttachmentCommentDraftInput {
    val imageIds = readyImageIds
    return ThreadAttachmentCommentDraftInput(
        content = boxContent(imageIds.size),
        anchor = pendingAnchor,
        attachmentIds = imageIds,
        mentions = editing?.mentions.orEmpty(),
    )
}

/** The box holds [this] draft as it was saved: saving it again changes nothing. */
internal fun ThreadAttachmentCommentDraft.isSavedAs(input: ThreadAttachmentCommentDraftInput): Boolean =
    content == input.content &&
        anchor == input.anchor &&
        images.map { it.id.value } == input.attachmentIds

/** A draft's images back in the box: the draft holds their uploads. */
internal fun ThreadAttachmentCommentDraft.composerImages(): List<ThreadAttachmentCommentComposerImage> =
    images.map { image ->
        ThreadAttachmentCommentComposerImage(
            localId = "draft-image-${image.id.value}",
            name = image.name,
            mimeType = image.mimeType,
            attachmentId = image.id.value,
            width = image.width,
            height = image.height,
            thumbnailUrl = image.thumbnailUrl,
            heldByDraft = true,
        )
    }

/** [draft] back in the box, with its time; the box's error goes. */
internal fun ThreadAttachmentCommentsDialogState.withDraftInBox(draft: ThreadAttachmentCommentDraft): ThreadAttachmentCommentsDialogState {
    val text = draft.boxText
    return copy(
        draft = TextFieldValue(text, selection = TextRange(text.length)),
        composerImages = draft.composerImages(),
        pendingAnchor = draft.anchor,
        pendingAnchorLabel = draft.anchor?.label ?: pendingAnchorLabel.takeIf { pendingAnchor == null },
        pendingQuoteLabel = null,
    ).clearAttachmentCommentsError()
}

/** The box after its words went (saved, sent): empty, and the next comment takes a time again. */
internal fun ThreadAttachmentCommentsDialogState.withEmptyBox(): ThreadAttachmentCommentsDialogState =
    copy(
        draft = TextFieldValue(),
        composerImages = emptyList(),
        pendingQuoteLabel = null,
        pendingAnchor = null,
        pendingAnchorLabel = pendingAnchorLabel.takeIf { pendingAnchor == null },
    )

/**
 * Whether the box offers Add image: where its images can upload ([uploadChannelId]), on a server
 * whose drafts read answered (comment images, slock#19510, ship with the drafts routes,
 * slock#19516). An older server takes no `attachmentIds` on a comment: it would post an image-only
 * one as "[1 attachment]" with no image.
 */
internal fun attachmentCommentTakesImages(uploadChannelId: String?, drafts: RaftAttachmentCommentDraftsState?): Boolean =
    !uploadChannelId.isNullOrBlank() && drafts?.supported == true

/** Whether a picked file can go on a comment: an image, never SVG (server `assertCommentImages`). */
internal fun PlatformFile.isAttachmentCommentImageFile(): Boolean {
    val mime = mimeType.orEmpty().substringBefore(';').trim().lowercase()
    if (mime.startsWith("image/svg")) return false
    if (mime.startsWith("image/")) return true
    if (mime.isNotEmpty() && mime != "application/octet-stream") return false
    val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
    return ext != "svg" && raftFilePreviewIsImageAttachment(fileName = fileName, mimeType = "")
}

/** Picked files as a comment takes them: images only, up to [AttachmentCommentComposerMaxImages] in the box. */
internal data class RaftAttachmentCommentImageAdmission(
    val admitted: List<PlatformFile>,
    val notImages: Int,
    val overLimit: Int,
)

internal fun admitAttachmentCommentImages(picked: List<PlatformFile>, inBox: Int): RaftAttachmentCommentImageAdmission {
    val images = picked.filter { it.isAttachmentCommentImageFile() }
    val room = (AttachmentCommentComposerMaxImages - inBox).coerceAtLeast(0)
    return RaftAttachmentCommentImageAdmission(
        admitted = images.take(room),
        notImages = picked.size - images.size,
        overLimit = (images.size - room).coerceAtLeast(0),
    )
}

private const val DraftExcerptChars = 40

/** A draft in a few words, to tell its buttons apart (web `useDraftExcerpt`): its text, else its time, else that it is one. */
internal fun attachmentCommentDraftExcerpt(
    draft: ThreadAttachmentCommentDraft,
    timeLabel: (String) -> String,
    mark: String,
): String {
    val words = draft.boxText.replace(Regex("\\s+"), " ").trim()
    if (words.isNotEmpty()) {
        return if (words.length > DraftExcerptChars) words.take(DraftExcerptChars).trimEnd() + "…" else words
    }
    return draft.anchor?.let { timeLabel(it.label) } ?: mark
}

internal const val AttachmentCommentDraftRowTestTag = "attachment-comment-draft"
internal const val AttachmentCommentDraftStatusTestTag = "attachment-comment-drafts-status"
internal const val AttachmentCommentComposerImagesTestTag = "attachment-comment-composer-images"

private val DraftCardEdge = 12.dp
private val DraftCardPaddingVertical = 10.dp
private val DraftAvatarSize = 19.dp

/**
 * The viewer's draft among the comments (web `CommentDraftRow`), as the comment it will be, with
 * the hairline "Draft · only you see it" tag. A tap puts it back in the box ([onOpen]; left out
 * where the viewer can't comment); Edit and Delete beside it. [editing]: it is in the box now.
 */
@Composable
internal fun AttachmentCommentDraftCard(
    draft: ThreadAttachmentCommentDraft,
    editing: Boolean,
    busy: Boolean,
    onOpen: (() -> Unit)?,
    onDelete: () -> Unit,
    onAnchorJump: ((ThreadAttachmentCommentAnchor) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Container)
    val mark = stringResource(Res.string.thread_comments_draft_mark)
    val draftAtTemplate = Res.string.thread_comments_draft_at
    val draftAt = stringResource(draftAtTemplate, draft.anchor?.label.orEmpty())
    val excerpt =
        remember(draft, draftAt, mark) {
            attachmentCommentDraftExcerpt(draft, timeLabel = { draftAt }, mark = mark)
        }
    val editLabel = stringResource(Res.string.thread_comments_edit_draft, excerpt)
    val deleteLabel = stringResource(Res.string.thread_comments_delete_draft, excerpt)
    val edge = if (editing) colors.lineStrong else colors.lineHairline.compositeOver(colors.layerCard)
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(AttachmentCommentDraftRowTestTag)
                .alpha(if (busy) 0.6f else 1f)
                .clip(shape)
                .background(colors.layerCard, shape)
                .border(RaftStroke.Hairline, edge, shape)
                .then(
                    if (onOpen != null && !busy) {
                        Modifier.raftClickable(onClick = onOpen, onClickLabel = editLabel, shape = shape)
                    } else {
                        Modifier
                    }
                )
                .padding(
                    start = DraftCardEdge + RaftStroke.Hairline,
                    end = 4.dp + RaftStroke.Hairline,
                    top = 4.dp + RaftStroke.Hairline,
                    bottom = DraftCardPaddingVertical + RaftStroke.Hairline,
                ),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val you = stringResource(Res.string.thread_author_you)
            RaftAppAvatarSticker(
                kind = RaftAvatarKind.Human,
                avatarWireValue = null,
                label = you,
                size = RaftAvatarSize.Xs,
                modifier = Modifier.size(DraftAvatarSize),
            )
            RaftText(
                text = you,
                style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold).withRaftTextRendering(),
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (onOpen != null) {
                RaftIconButton(
                    onClick = onOpen,
                    tooltip = editLabel,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Md,
                    enabled = !busy,
                ) {
                    RaftLucideIcon(RaftLucideIconName.Pencil, modifier = Modifier.size(16.dp), color = raftArgbHex(colors.foregroundMuted))
                }
            }
            RaftIconButton(
                onClick = onDelete,
                tooltip = deleteLabel,
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Md,
                enabled = !busy,
            ) {
                RaftLucideIcon(RaftLucideIconName.Trash2, modifier = Modifier.size(16.dp), color = raftArgbHex(colors.foregroundMuted))
            }
        }
        // The row's status, as an Artifact draft's hairline tag (web `Badge appearance="outline"`).
        val tagShape = RoundedCornerShape(RaftRadius.Chip)
        RaftText(
            text = mark,
            style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold).withRaftTextRendering(),
            color = colors.foregroundMuted,
            maxLines = 1,
            modifier =
                Modifier
                    .border(RaftStroke.Hairline, colors.lineField, tagShape)
                    .padding(horizontal = 6.dp, vertical = 1.dp)
        )
        val anchor = draft.anchor
        if (anchor != null) {
            AttachmentCommentDraftTimeChip(
                label = anchor.label,
                onClick = onAnchorJump?.let { jump -> { jump(anchor) } },
            )
        }
        val words = draft.boxText
        if (words.isNotBlank()) {
            RaftMarkdownBody(
                body = words,
                textStyle = RaftType.Body.copy(color = colors.foreground),
                modifier = Modifier.padding(end = DraftCardEdge - 4.dp),
                minInlineLineHeight = RaftTheme.typography.body.lineHeight
            )
        }
        if (draft.images.isNotEmpty()) {
            val images = remember(draft.images) { draft.images.map { it.toDraftImageItem() } }
            AttachmentCommentImages(images = images, onOpenImage = null)
        }
    }
}

/** A draft's time, as a comment's anchor chip: pausing the open video there. */
@Composable
private fun AttachmentCommentDraftTimeChip(label: String, onClick: (() -> Unit)?) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Chip)
    Row(
        modifier =
            Modifier
                .clip(shape)
                .background(colors.fillMuted, shape)
                .then(
                    if (onClick != null) {
                        Modifier.raftClickable(onClick = onClick, onClickLabel = stringResource(Res.string.thread_comments_jump_to_location), shape = shape)
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RaftLucideIcon(RaftLucideIconName.MapPin, modifier = Modifier.size(12.dp), color = raftArgbHex(colors.foreground))
        RaftText(
            text = label,
            style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold).withRaftTextRendering(),
            color = colors.foreground,
            maxLines = 1,
        )
    }
}

private fun Attachment.toDraftImageItem(): RaftThreadAttachmentItem =
    RaftThreadAttachmentItem(
        id = id.value,
        name = name,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        thumbnailUrl = thumbnailUrl,
        width = width,
        height = height,
        rasterPreviewUrl = rasterPreviewUrl,
    )

/**
 * The images in a comment's box, above it (slock#19530), as the message composer's tray
 * (raft-ui `ComposerAttachment`): each image tile with its remove sticker ([onRemove]); one still
 * uploading shows the uploading overlay, one that failed the failed one.
 */
@Composable
internal fun AttachmentCommentComposerImages(
    images: List<ThreadAttachmentCommentComposerImage>,
    enabled: Boolean,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (images.isEmpty()) return
    val uploading = stringResource(Res.string.thread_composer_attachment_uploading)
    val failed = stringResource(Res.string.thread_composer_attachment_upload_failed)
    val remove = stringResource(Res.string.common_remove)
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(AttachmentCommentComposerImagesTestTag)
                .horizontalScroll(rememberScrollState())
                // The tray keeps room above and at the end for the remove sticker (`pt-1.5 pe-1.5`).
                .padding(top = RaftComposerAttachmentRemoveOverhang, end = RaftComposerAttachmentRemoveOverhang),
        horizontalArrangement = Arrangement.spacedBy(RaftComposerAttachmentGap)
    ) {
        images.forEach { image ->
            RaftComposerAttachment {
                RaftComposerAttachmentImage(modifier = Modifier.semantics { contentDescription = image.name }) {
                    val attachmentId = image.attachmentId
                    if (attachmentId != null) {
                        ThreadImageAttachmentContent(
                            attachment =
                                RaftThreadAttachmentItem(
                                    id = attachmentId,
                                    name = image.name,
                                    mimeType = image.mimeType,
                                    thumbnailUrl = image.thumbnailUrl,
                                    width = image.width,
                                    height = image.height,
                                ),
                            fit = RaftMessageImageFit.Cover,
                        )
                    }
                }
                when {
                    image.failed ->
                        RaftComposerAttachmentOverlay(phase = RaftComposerAttachmentPhase.Failed, percent = null, label = failed)
                    image.uploading ->
                        RaftComposerAttachmentOverlay(phase = RaftComposerAttachmentPhase.Uploading, percent = null, label = uploading)
                }
                RaftComposerAttachmentRemove(
                    onClick = { onRemove(image.localId) },
                    enabled = enabled,
                    contentDescription = "$remove ${image.name}",
                )
            }
        }
    }
}

/**
 * A phone's line for the drafts under the video, whether the comments are open or not (web
 * `CommentDraftStatusLine`): "2 unsent drafts" and Send, the line's only button. A send that
 * stopped says so, with Retry; drafts that never loaded say that, with Retry.
 */
@Composable
internal fun RaftAttachmentCommentDraftStatusLine(
    state: RaftAttachmentCommentDraftsState,
    onSend: () -> Unit,
    onRetryLoad: () -> Unit,
    modifier: Modifier = Modifier,
    /** The system navigation bar, when the line is the last thing on the page. */
    bottomSafeArea: Dp = 0.dp,
) {
    val count = state.count
    val failedText =
        when {
            state.loadFailed -> stringResource(Res.string.thread_comments_drafts_load_failed)
            state.sendFailed && count > 0 -> stringResource(Res.string.thread_comments_send_drafts_failed)
            else -> null
        }
    if (count == 0 && failedText == null) return
    RaftDesignSystemTheme {
        val colors = RaftTheme.colors
        Column(modifier = modifier.fillMaxWidth().testTag(AttachmentCommentDraftStatusTestTag)) {
            Box(Modifier.fillMaxWidth().heightIn(min = RaftStroke.Hairline, max = RaftStroke.Hairline).background(colors.lineSeam.compositeOver(colors.layerCard)))
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(colors.layerCard)
                        .padding(bottom = bottomSafeArea)
                        .heightIn(min = 44.dp)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val text =
                    failedText
                        ?: if (count == 1) {
                            stringResource(Res.string.thread_comments_unsent_drafts_one, count)
                        } else {
                            stringResource(Res.string.thread_comments_unsent_drafts_other, count)
                        }
                RaftText(
                    text = text,
                    style = RaftTheme.typography.footnote.withRaftTextRendering(),
                    color = if (failedText != null) colors.dangerStrong else colors.foregroundMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                RaftButton(
                    text = stringResource(if (failedText != null) Res.string.common_retry else Res.string.common_send),
                    onClick = if (state.loadFailed) onRetryLoad else onSend,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    enabled = !state.sending,
                    loading = state.sending,
                )
            }
        }
    }
}

/** Deleting a draft with images asks first: its uploads go with it, and it can't be made again (web `useDeleteCommentDraft`). */
@Composable
internal fun RaftAttachmentCommentDeleteImageDraftDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    RaftDesignSystemTheme {
        RaftDialog(
            onDismissRequest = onDismiss,
            title = stringResource(Res.string.thread_comments_delete_image_draft_title),
            description = stringResource(Res.string.thread_comments_delete_image_draft_body),
            dismissOnClickOutside = false,
            closeLabel = stringResource(Res.string.common_close),
            footer = {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = onDismiss,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                )
                RaftButton(
                    text = stringResource(Res.string.thread_comments_delete_image_draft_confirm),
                    onClick = onConfirm,
                    variant = RaftButtonVariant.Danger,
                    size = RaftButtonSize.Lg,
                )
            },
        )
    }
}

/** The drafts routes for one attachment (slock#19516). Null: the page's authority went, nothing was asked. */
internal interface RaftAttachmentCommentDraftsGateway {
    suspend fun load(): ThreadApiResult<List<ThreadAttachmentCommentDraft>>?

    suspend fun save(draftId: String?, input: ThreadAttachmentCommentDraftInput): ThreadApiResult<ThreadAttachmentCommentDraft>?

    suspend fun delete(draftId: String): ThreadApiResult<Unit>?

    suspend fun send(draftIds: List<String>): ThreadApiResult<ThreadAttachmentCommentDraftSendResult>?
}

/** What the drafts tell the person, as a toast. */
internal sealed interface RaftAttachmentCommentDraftNotice {
    /**
     * Words could not be kept as a draft; they are back in the box (or wait for it). [serverMessage]
     * is the server's own sentence when it refused (web shows it), e.g. an image from another
     * conversation (slock#19609 `attachment_not_found`); null: the generic text.
     */
    data class SaveFailed(val serverMessage: String? = null) : RaftAttachmentCommentDraftNotice

    data object DeleteFailed : RaftAttachmentCommentDraftNotice

    /** Deleted; [undo] saves it again (a draft without images: one with images can't be made again). */
    data class Deleted(val undo: (() -> Unit)?) : RaftAttachmentCommentDraftNotice
}

/** How saving the box as a draft went. */
internal sealed interface RaftAttachmentCommentBoxSave {
    /** Nothing in the box to keep. */
    data object Empty : RaftAttachmentCommentBoxSave

    data class Saved(val draft: ThreadAttachmentCommentDraft) : RaftAttachmentCommentBoxSave

    /** [serverMessage]: the server's sentence when it refused the save. */
    data class Failed(val serverMessage: String? = null) : RaftAttachmentCommentBoxSave
}

/**
 * The comment box with drafts on a video's preview (web `useCommentDraftComposer` +
 * `useAttachmentCommentDrafts`, phone form). The box itself ([readBox] / [writeBox]) is the
 * comments panel's state, gone while the comments are closed; the drafts outlive it. Whatever
 * changes what the box is about (saving it, opening a draft, sending, deleting) goes one at a time.
 */
internal class RaftAttachmentCommentDraftsController(
    private val attachmentId: String,
    private val scope: CoroutineScope,
    private val gateway: RaftAttachmentCommentDraftsGateway,
    private val readBox: () -> ThreadAttachmentCommentsDialogState?,
    private val writeBox: (ThreadAttachmentCommentsDialogState) -> Unit,
    /** Comments were posted some other way (a batch of drafts): the list loads again. */
    private val onCommentsPosted: () -> Unit,
    private val notify: (RaftAttachmentCommentDraftNotice) -> Unit,
) {
    /** Null until [start]: not a video's preview. */
    var drafts: RaftAttachmentCommentDraftsState? by mutableStateOf(null)
        private set

    /** A draft with images whose deletion waits for the person's yes. */
    var deleteAsked: ThreadAttachmentCommentDraft? by mutableStateOf(null)
        private set

    private val turn = Mutex()
    private val uploads = mutableMapOf<String, Deferred<String?>>()

    /** A box that closed and could not be saved: its words go back in when it opens again. */
    private var leftover: ThreadAttachmentCommentsDialogState? = null

    fun start() {
        if (drafts != null) return
        drafts = RaftAttachmentCommentDraftsState()
        scope.launch { load() }
    }

    fun reload() {
        scope.launch { load() }
    }

    private suspend fun load() {
        val result = gateway.load()
        val current = drafts ?: return
        drafts =
            when (result) {
                is ThreadApiResult.Success -> current.withLoadedDrafts(result.data)
                is ThreadApiResult.Failure -> current.withDraftsLoadFailed(unsupported = result.meansNoAttachmentCommentDrafts())
                null -> current.withDraftsLoadFailed(unsupported = false)
            }
    }

    /** An image of the box is uploading: saves and sends wait for it. */
    fun trackUpload(localId: String, upload: Deferred<String?>) {
        uploads[localId] = upload
    }

    fun forgetUpload(localId: String) {
        uploads.remove(localId)?.cancel()
    }

    /** The box with every upload settled: each image has its id, or failed. */
    suspend fun settled(box: ThreadAttachmentCommentsDialogState): ThreadAttachmentCommentsDialogState {
        if (!box.hasUploadingImages) return box
        val images =
            box.composerImages.map { image ->
                if (!image.uploading) return@map image
                val id = runCatching { uploads[image.localId]?.await() }.getOrNull()
                image.copy(attachmentId = id, failed = id == null)
            }
        return box.copy(composerImages = images)
    }

    /** The words a closed box could not keep, once. */
    fun takeLeftover(): ThreadAttachmentCommentsDialogState? = leftover.also { leftover = null }

    /**
     * Saves what [box] holds as a draft: a new one, or the edit of the one it holds. An edit of a
     * draft that went meanwhile (sent or deleted on another device) is saved as a new draft,
     * without the images that went with it. The box's edit ends either way but on failure.
     */
    suspend fun saveBox(box0: ThreadAttachmentCommentsDialogState): RaftAttachmentCommentBoxSave {
        val current = drafts?.takeIf { it.supported } ?: return RaftAttachmentCommentBoxSave.Failed()
        val box = settled(box0)
        val editing = current.editing
        if (box.draft.text.isBlank() && box.readyImageIds.isEmpty()) {
            drafts = drafts?.copy(editingId = null)
            return RaftAttachmentCommentBoxSave.Empty
        }
        val input = box.draftInput(editing)
        if (editing != null && editing.isSavedAs(input)) {
            drafts = drafts?.copy(editingId = null)
            return RaftAttachmentCommentBoxSave.Saved(editing)
        }
        var result = gateway.save(editing?.id, input)
        if (editing != null && result is ThreadApiResult.Failure && result.isAttachmentCommentDraftGone()) {
            val held = editing.images.map { it.id.value }.toSet()
            val kept = input.attachmentIds.filterNot { it in held }
            result = gateway.save(null, input.copy(attachmentIds = kept, content = box.boxContent(kept.size)))
            onCommentsPosted()
            drafts = drafts?.withoutDrafts(listOf(editing.id))
        }
        return when (result) {
            is ThreadApiResult.Success -> {
                drafts = drafts?.withSavedDraft(result.data)?.copy(editingId = null)
                RaftAttachmentCommentBoxSave.Saved(result.data)
            }
            is ThreadApiResult.Failure -> RaftAttachmentCommentBoxSave.Failed(result.refusalSentence())
            null -> RaftAttachmentCommentBoxSave.Failed()
        }
    }

    /** The comments closed with [box] as it was: its words are kept as a draft (a phone's close). */
    fun closeBox(box: ThreadAttachmentCommentsDialogState) {
        val current = drafts?.takeIf { it.supported } ?: return
        if (box.boxIsEmpty && current.editingId == null) return
        scope.launch {
            turn.withLock {
                val saved = saveBox(box)
                if (saved is RaftAttachmentCommentBoxSave.Failed) {
                    leftover = box
                    notify(RaftAttachmentCommentDraftNotice.SaveFailed(saved.serverMessage))
                }
            }
        }
    }

    /** Back into the box with its time; what the box held is saved first (failed: it stays, and opens nothing). */
    fun openDraft(draft: ThreadAttachmentCommentDraft) {
        scope.launch {
            turn.withLock {
                val current = drafts ?: return@withLock
                if (current.sending || current.editingId == draft.id) return@withLock
                val box = readBox() ?: return@withLock
                if (!box.boxIsEmpty || current.editingId != null) {
                    writeBox(box.withEmptyBox().copy(sending = true))
                    val saved = saveBox(box)
                    if (saved is RaftAttachmentCommentBoxSave.Failed) {
                        readBox()?.let { writeBox(box.copy(sending = false)) }
                        notify(RaftAttachmentCommentDraftNotice.SaveFailed(saved.serverMessage))
                        return@withLock
                    }
                }
                val now = drafts?.drafts?.firstOrNull { it.id == draft.id }
                val shown = readBox() ?: return@withLock
                if (now == null) {
                    writeBox(shown.copy(sending = false))
                    return@withLock
                }
                writeBox(shown.withDraftInBox(now).copy(sending = false))
                drafts = drafts?.copy(editingId = now.id)
            }
        }
    }

    /** Send while a draft is in the box: that draft goes, with the box's words as they are now. */
    fun sendEdited() {
        val box = readBox() ?: return
        if (box.sending) return
        writeBox(box.copy(sending = true).clearAttachmentCommentsError())
        scope.launch {
            turn.withLock {
                when (val saved = saveBox(box)) {
                    is RaftAttachmentCommentBoxSave.Saved -> {
                        readBox()?.let { writeBox(it.withEmptyBox().copy(sending = false)) }
                        sendNow(listOf(saved.draft.id))
                    }
                    RaftAttachmentCommentBoxSave.Empty -> readBox()?.let { writeBox(it.copy(sending = false)) }
                    is RaftAttachmentCommentBoxSave.Failed -> {
                        readBox()?.let { writeBox(it.copy(sending = false)) }
                        notify(RaftAttachmentCommentDraftNotice.SaveFailed(saved.serverMessage))
                    }
                }
            }
        }
    }

    /** Every draft, as one batch; the one in the box is saved first. One press at a time. */
    fun sendAll() {
        val current = drafts ?: return
        if (current.sending) return
        drafts = current.copy(sending = true, sendFailed = false)
        scope.launch {
            turn.withLock {
                val box = readBox()
                if (box != null && drafts?.editingId != null) {
                    val saved = saveBox(box)
                    if (saved is RaftAttachmentCommentBoxSave.Failed) {
                        drafts = drafts?.copy(sending = false)
                        notify(RaftAttachmentCommentDraftNotice.SaveFailed(saved.serverMessage))
                        return@withLock
                    }
                    readBox()?.let { writeBox(it.withEmptyBox()) }
                }
                drafts = drafts?.copy(sending = false)
                sendNow(null)
            }
        }
    }

    /** Posts [draftIds] (all when null) as one batch: what was posted leaves, the one it stopped at and those after stay. */
    private suspend fun sendNow(draftIds: List<String>?) {
        val current = drafts ?: return
        val batch = draftIds ?: current.drafts.orEmpty().map { it.id }
        if (batch.isEmpty()) return
        drafts = current.copy(sending = true, sendFailed = false)
        val result = gateway.send(batch)
        val after = drafts ?: return
        when (result) {
            is ThreadApiResult.Success -> {
                val posted = result.data.postedDraftIds
                drafts = after.withoutDrafts(posted).copy(sending = false, sendFailed = result.data.failed != null)
                if (posted.isNotEmpty()) onCommentsPosted()
                // Some stayed, or were gone already: the list says what is true now.
                if (posted.size < batch.size) load()
            }
            else -> {
                drafts = after.copy(sending = false, sendFailed = true)
                // The answer may be lost after some were posted: both lists say what is true now.
                onCommentsPosted()
                load()
            }
        }
    }

    /** Delete: one with images asks first; one without goes at once, with Undo. */
    fun delete(draft: ThreadAttachmentCommentDraft) {
        if (draft.images.isNotEmpty()) {
            deleteAsked = draft
            return
        }
        deleteNow(draft, undoable = true)
    }

    fun confirmDelete() {
        val asked = deleteAsked ?: return
        deleteAsked = null
        deleteNow(asked, undoable = false)
    }

    fun dismissDelete() {
        deleteAsked = null
    }

    private fun deleteNow(draft: ThreadAttachmentCommentDraft, undoable: Boolean) {
        leaveDeleted(draft)
        drafts = drafts?.withoutDrafts(listOf(draft.id))
        scope.launch {
            turn.withLock {
                val result = gateway.delete(draft.id)
                when {
                    result is ThreadApiResult.Success ->
                        notify(RaftAttachmentCommentDraftNotice.Deleted(undo = if (undoable) ({ undoDelete(draft) }) else null))
                    // Sent or deleted from another device: its comment shows.
                    result is ThreadApiResult.Failure && result.isAttachmentCommentDraftGone() -> {
                        onCommentsPosted()
                        load()
                    }
                    else -> {
                        drafts = drafts?.withSavedDraft(draft)
                        notify(RaftAttachmentCommentDraftNotice.DeleteFailed)
                    }
                }
            }
        }
    }

    private fun undoDelete(draft: ThreadAttachmentCommentDraft) {
        scope.launch {
            turn.withLock {
                val input =
                    ThreadAttachmentCommentDraftInput(
                        content = draft.content,
                        anchor = draft.anchor,
                        mentions = draft.mentions,
                    )
                when (val result = gateway.save(null, input)) {
                    is ThreadApiResult.Success -> drafts = drafts?.withSavedDraft(result.data)
                    is ThreadApiResult.Failure -> notify(RaftAttachmentCommentDraftNotice.SaveFailed(result.refusalSentence()))
                    null -> notify(RaftAttachmentCommentDraftNotice.SaveFailed())
                }
            }
        }
    }

    /** The draft in the box is being deleted: the box leaves it; words changed in it stay, as a new comment's. */
    private fun leaveDeleted(draft: ThreadAttachmentCommentDraft) {
        if (drafts?.editingId != draft.id) return
        drafts = drafts?.copy(editingId = null)
        val box = readBox() ?: return
        val own = box.composerImages.filterNot { it.heldByDraft }
        val changed = box.draft.text != draft.boxText || own.isNotEmpty()
        writeBox(
            if (changed) {
                box.copy(composerImages = own)
            } else {
                box.withEmptyBox()
            }
        )
    }
}

/**
 * The server's sentence for a refused draft save (a 4xx with `{error}`), as the web shows it: e.g.
 * 400 `attachment_not_found` "An image of this draft is no longer available. Add it again." when an
 * image was uploaded to another conversation (slock#19609). Null for a dropped connection or a
 * server error, which say the generic text.
 */
internal fun ThreadApiResult.Failure.refusalSentence(): String? =
    takeIf { code in 400..499 }?.toThreadAttachmentCommentsFailureProjection()?.serverMessage?.trim()?.takeIf { it.isNotBlank() }
