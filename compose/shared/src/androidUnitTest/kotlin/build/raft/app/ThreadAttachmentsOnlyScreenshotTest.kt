package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.initialThreadRepliesReadModel
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.raftMessageBodyTextStyle
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * botiverse/slock #17700, attachment-only messages:
 *  - a message sent with a file and no words shows only the file, never its stored "[1 attachment]"
 *    body;
 *  - inline reply rows label a reply's attachments in the viewer's language: "N attachments" alone for
 *    a reply without words, "test · N attachments" beside words, nothing for a reply without files.
 * English and Chinese. Reports land in `build/reports/home-screenshots/`; verify / record as
 * [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThreadAttachmentsOnlyScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h520dp-xxhdpi")
    fun english() = capture("thread.attachments-only")

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h520dp-xxhdpi")
    fun chinese() = capture("thread.attachments-only.zh")

    private fun capture(name: String) =
        RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme { AttachmentsOnlyRows() }
            }
        }
}

private fun reply(id: String, seq: Long, content: String, senderId: String, name: String, minute: Int, attachmentCount: Int?) =
    ReplyPreview(
        messageId = id,
        seq = seq,
        content = content,
        senderId = senderId,
        senderType = "user",
        senderName = name,
        createdAt = "2026-12-01T10:${minute}:00Z",
        senderDisplayName = name,
        attachmentCount = attachmentCount,
    )

private val attachmentsOnlyMessages =
    listOf(
        RaftThreadMessageItem(
            id = "msg-attachments-only",
            authorId = "user-huxijin",
            authorName = "huxijin",
            authorKind = "human",
            avatarLabel = "H",
            timestampLabel = "2026-12-01T10:02:00Z",
            body = "[1 attachment]",
            attachments =
                listOf(
                    RaftThreadAttachmentItem(
                        id = "att-notes",
                        name = "release-notes.pdf",
                        mimeType = "application/pdf",
                        sizeLabel = "240 KB",
                        sizeBytes = 245_760,
                    )
                ),
        ),
        RaftThreadMessageItem(
            id = "msg-with-replies",
            authorId = "user-artin",
            authorName = "artin",
            authorKind = "human",
            avatarLabel = "A",
            timestampLabel = "2026-12-01T10:05:00Z",
            body = "Screens for the new sign-in flow, please check.",
            threadChannelId = "thread-msg-with-replies",
            replyCount = 3,
            inlineReplies =
                initialThreadRepliesReadModel(
                    replies =
                        listOf(
                            reply("reply-1", 1, "[1 attachment]", "user-huxijin", "huxijin", 10, attachmentCount = 1),
                            reply("reply-2", 2, "test", "user-lagoon", "Lagoon", 11, attachmentCount = 2),
                            reply("reply-3", 3, "Looks good to me.", "user-artin", "artin", 12, attachmentCount = null),
                        ),
                    replyCount = 3,
                    limit = InlineThreadReplyPreviewLimit,
                ),
        ),
    )

@Composable
private fun AttachmentsOnlyRows() {
    Column(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
        attachmentsOnlyMessages.forEach { message ->
            ThreadMessageCard(
                message = message,
                messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                timestampLabel = message.timestampLabel.substring(11, 16),
                onShowActions = {},
                onOpenMember = {},
                onOpenThread = {},
                onOpenTask = {},
                onOpenTaskStatusMenu = {},
                onToggleReaction = {},
                onOpenAttachment = {},
                onOpenMarkdownTag = { _, _ -> },
                onOpenMarkdownUrl = {},
            )
        }
    }
}
