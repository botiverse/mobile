package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/*
 * A message sent with attachments and no words stores a placeholder as its content ("[1 attachment]",
 * "[1 个附件]", ...), because the send route requires content: the web composer writes it in the
 * sender's language, the app composer in English (threadComposerMessageBodyForSend). It is not words
 * anyone wrote, and it is frozen in the sender's language, so the timeline body hides it and the
 * inline reply rows label the attachments in the viewer's language instead.
 *
 * Port of botiverse/slock `packages/web/src/utils/attachmentsOnlyPlaceholder.ts` (#17700): every
 * web locale's rendering of `message.composer.attachmentsOnlyBody`, for any count, so a placeholder
 * stored by a sender in another language is recognised too. A translation change adds a pattern and
 * keeps the old one: stored rows keep the old text. `[0-9]`, not `\d`: JavaScript's `\d` is ASCII
 * only, which Kotlin/Native's regex does not promise.
 */
private val AttachmentsOnlyPlaceholderPatterns: List<Regex> =
    listOf(
        // en
        Regex("""^\[[0-9]+ attachments?\]$"""),
        // es
        Regex("""^\[[0-9]+ archivos? adjuntos?\]$"""),
        // pt-br
        Regex("""^\[[0-9]+ anexos?\]$"""),
        // ru
        Regex("""^\[[0-9]+ вложени[еяй]\]$"""),
        // ko
        Regex("""^\[첨부 파일 [0-9]+개\]$"""),
        // ja
        Regex("""^\[添付ファイル [0-9]+ 件\]$"""),
        // zh-cn
        Regex("""^\[[0-9]+ 个附件\]$"""),
        // zh-tw
        Regex("""^\[[0-9]+ 個附件\]$"""),
    )

/** Whether [content] is, in any display locale, the stored attachments-only placeholder. */
@RaftCoreInternalApi fun isAttachmentsOnlyPlaceholder(content: String?): Boolean {
    if (content.isNullOrEmpty()) return false
    val trimmed = content.trim()
    // Every placeholder is short and bracketed; skip the patterns for real text.
    if (trimmed.length > 40 || !trimmed.startsWith("[")) return false
    return AttachmentsOnlyPlaceholderPatterns.any { it.matches(trimmed) }
}

/**
 * The words of a message beside its attachments: [content], or "" when it is only the
 * attachments-only placeholder and attachments are there to show. Without attachments the content
 * is kept as written.
 */
@RaftCoreInternalApi fun messageTextBesideAttachments(content: String, attachmentCount: Int?): String =
    if (attachmentCount != null && attachmentCount > 0 && isAttachmentsOnlyPlaceholder(content)) "" else content
