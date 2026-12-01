package build.raft.app

import build.raft.app.data.SharedMessageTranslationSettings
import build.raft.app.data.TranslationModePreference
import build.raft.app.data.isAttachmentsOnlyPlaceholder
import build.raft.app.data.messageTextBesideAttachments
import build.raft.app.data.parseMessageQuoteSegments
import build.raft.app.markdown.markdownToPreviewText
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.ThreadRepliesReadModel
import build.raft.app.network.sync.applyReplyUpdate
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadQuoteReplyBlock
import build.raft.app.thread.hasAttachmentsOnlyPlaceholderBody
import build.raft.app.thread.isTranslationEligible
import build.raft.app.thread.threadComposerMessageBodyForSend
import build.raft.app.thread.threadInlineReplyContentLine
import build.raft.app.thread.threadInlineReplyPreviewText
import build.raft.app.thread.threadQuoteReplyBlocks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * botiverse/slock #17700: a message sent with attachments and no words stores "[N attachment(s)]"
 * (in the sender's language) as its content. The body hides it, translation skips it, and inline
 * reply rows label the attachments in the viewer's language instead.
 */
class AttachmentsOnlyPlaceholderTest {
    private val attachment = RaftThreadAttachmentItem(id = "att-1", name = "photo.png", mimeType = "image/png")

    @Test
    fun everyWebLocalesPlaceholderIsRecognisedForAnyCount() {
        for (count in listOf(1, 2, 5, 21, 30)) {
            val plural = count != 1
            listOf(
                "[$count ${if (plural) "attachments" else "attachment"}]",
                "[$count ${if (plural) "archivos adjuntos" else "archivo adjunto"}]",
                "[$count ${if (plural) "anexos" else "anexo"}]",
                "[첨부 파일 ${count}개]",
                "[添付ファイル $count 件]",
                "[$count 个附件]",
                "[$count 個附件]",
            ).forEach { placeholder -> assertTrue(isAttachmentsOnlyPlaceholder(placeholder), placeholder) }
        }
        listOf("[1 вложение]", "[3 вложения]", "[5 вложений]").forEach { assertTrue(isAttachmentsOnlyPlaceholder(it), it) }
        // The app composer's own body is one of them.
        assertTrue(isAttachmentsOnlyPlaceholder(threadComposerMessageBodyForSend("", attachmentCount = 1)))
        assertTrue(isAttachmentsOnlyPlaceholder(threadComposerMessageBodyForSend(" ", attachmentCount = 3)))
        assertTrue(isAttachmentsOnlyPlaceholder("  [2 attachments]\n"))
    }

    @Test
    fun realWordsAreNeverMatched() {
        listOf(
            "",
            "see [1 attachment]",
            "[1 attachment] here",
            "[attachment]",
            "[1 attachments please]",
            "1 attachment",
            "[x attachments]",
        ).forEach { assertFalse(isAttachmentsOnlyPlaceholder(it), it) }
        assertEquals("[1 attachment]", messageTextBesideAttachments("[1 attachment]", attachmentCount = 0))
        assertEquals("", messageTextBesideAttachments("[1 attachment]", attachmentCount = 1))
        assertEquals("hi", messageTextBesideAttachments("hi", attachmentCount = 1))
    }

    @Test
    fun theBodyIsHiddenOnlyWhenTheMessageHasAttachments() {
        val placeholder = RaftThreadMessageItem(id = "m1", authorId = "a", authorName = "A", body = "[1 个附件]")
        assertFalse(placeholder.hasAttachmentsOnlyPlaceholderBody())
        assertTrue(placeholder.copy(attachments = listOf(attachment)).hasAttachmentsOnlyPlaceholderBody())
        assertFalse(placeholder.copy(body = "看图", attachments = listOf(attachment)).hasAttachmentsOnlyPlaceholderBody())
        assertFalse(
            placeholder.copy(messageType = "System", attachments = listOf(attachment)).hasAttachmentsOnlyPlaceholderBody()
        )
    }

    @Test
    fun thePlaceholderIsNotTranslated() {
        val settings =
            SharedMessageTranslationSettings(
                loaded = true,
                serverId = "server-1",
                serverTranslationEnabled = true,
                providerAvailable = true,
                translationMode = TranslationModePreference.Automatic,
                effectiveLanguage = "en",
            )
        val message =
            RaftThreadMessageItem(id = "m1", authorId = "a", authorName = "A", body = "[1 个附件]", attachments = listOf(attachment))
        assertFalse(message.isTranslationEligible(settings))
        assertTrue(message.copy(body = "看这张图").isTranslationEligible(settings))
    }

    @Test
    fun aQuoteSentWithFilesAndNoWordsDropsThePlaceholderAfterItsQuotes() {
        val quoted =
            build.raft.app.model.ResolvedInlineQuote(
                messageId = "54a733de-0001-4000-8000-000000000001",
                shortId = "54a733de",
                authorName = "Alice",
                authorType = "user",
                createdAt = "2026-11-22T08:00:00.000Z",
                isPartial = true,
            )
        val segments = parseMessageQuoteSegments("> first\n> msg=54a733de\n\n[1 attachment]")
        assertEquals(
            listOf(ThreadQuoteReplyBlock.Card(blockIndex = 0, excerpt = "first", quote = quoted)),
            threadQuoteReplyBlocks(segments, mapOf("0" to quoted), hasAttachments = true),
        )
        // Without attachments the text is words and stays.
        val kept = threadQuoteReplyBlocks(segments, mapOf("0" to quoted)).last()
        assertTrue(kept is ThreadQuoteReplyBlock.Markdown && kept.markdown.trim() == "[1 attachment]", kept.toString())
    }

    @Test
    fun inlineReplyRowsLabelTheAttachmentsBesideOrInsteadOfTheWords() {
        assertEquals("", threadInlineReplyPreviewText("[1 attachment]", attachmentCount = 1))
        assertEquals("", threadInlineReplyPreviewText("[2 个附件]", attachmentCount = 2))
        assertEquals("", threadInlineReplyPreviewText("> first\n> msg=54a733de\n\n[1 attachment]", attachmentCount = 1))
        assertEquals("test", threadInlineReplyPreviewText("test", attachmentCount = 1))
        // Older server: no count, the content reads as before (the one-line Markdown flattening).
        assertEquals(markdownToPreviewText("[1 attachment]"), threadInlineReplyPreviewText("[1 attachment]"))

        assertEquals("1 个附件", threadInlineReplyContentLine(text = "", attachmentsLabel = "1 个附件"))
        assertEquals("test · 1 个附件", threadInlineReplyContentLine(text = "test", attachmentsLabel = "1 个附件"))
        assertEquals("test", threadInlineReplyContentLine(text = "test", attachmentsLabel = null))
    }

    @Test
    fun aReplyUpdateCarryingTheAttachmentListCorrectsTheCount() {
        val reply =
            ReplyPreview(
                messageId = "r1",
                seq = 4,
                content = "test",
                senderId = "u1",
                senderType = "user",
                senderName = "U",
                createdAt = "2026-12-01T08:00:00.000Z",
                attachmentCount = 2,
            )
        val model = ThreadRepliesReadModel(replies = listOf(reply), replyCount = 1, snapshotSeq = 4)
        // An attachment revoked: same words, same version, one attachment left.
        val revoked = model.applyReplyUpdate("r1", 4, "test", "2026-12-01T08:00:00.000Z", attachmentCount = 1)
        assertEquals(1, revoked.replies.single().attachmentCount)
        assertEquals("test", revoked.replies.single().content)
        // The last one revoked: no count.
        assertEquals(null, model.applyReplyUpdate("r1", 4, "test", "2026-12-01T08:00:00.000Z", attachmentCount = 0).replies.single().attachmentCount)
        // An update without the list leaves the count; an older copy never changes it.
        val edited = model.applyReplyUpdate("r1", 4, "edited", "2026-12-01T09:00:00.000Z")
        assertEquals("edited", edited.replies.single().content)
        assertEquals(2, edited.replies.single().attachmentCount)
        assertSame(model, model.applyReplyUpdate("r1", 4, "old", "2026-12-01T07:00:00.000Z", attachmentCount = 1))
        assertSame(model, model.applyReplyUpdate("r1", 4, "test", "2026-12-01T08:00:00.000Z", attachmentCount = 2))
    }
}
