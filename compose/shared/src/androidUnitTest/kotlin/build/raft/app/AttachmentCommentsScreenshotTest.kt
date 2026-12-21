package build.raft.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import build.raft.app.data.ThreadAttachmentCommentAnchor
import build.raft.app.data.ThreadAttachmentCommentDraft
import build.raft.app.data.ThreadAttachmentCommentItem
import build.raft.app.data.ThreadAttachmentCommentsPage
import build.raft.app.data.label
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadAttachmentCommentsDialogState
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The comments under an attachment as message rows (web `AttachmentCommentsPanel`): one on the whole
 * file, the viewer's draft, one pinned to a place, and a place on the comment being written.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h560dp-xhdpi")
class AttachmentCommentsScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun light() = capture("files.attachment-comments", RaftAppAppearance.Light)

    @Test
    fun dark() = capture("files.attachment-comments.dark", RaftAppAppearance.Dark)

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            PageHoverHost(appearance) {
                RaftAttachmentCommentsPanel(
                    state =
                        ThreadAttachmentCommentsDialogState(
                            attachment = RaftThreadAttachmentItem(id = "att-1", name = "launch-cut.mp4", mimeType = "video/mp4"),
                            status = "loaded",
                            page =
                                ThreadAttachmentCommentsPage(
                                    comments =
                                        listOf(
                                            comment("c1", "agent", "Cindy", "The sound is level now.", null),
                                            comment("c2", "user", "Artea", "Please keep the tag inset consistent with the field below.", 42.5),
                                        ),
                                    threadChannelId = "thread",
                                    viewer = null,
                                ),
                            pendingAnchorLabel = "0:58",
                        ),
                    onDraftChange = {},
                    onRetry = {},
                    onSend = {},
                    onClearAnchor = {},
                    modifier = Modifier.fillMaxSize(),
                    drafts =
                        RaftAttachmentCommentDraftsState().withLoadedDrafts(
                            listOf(
                                ThreadAttachmentCommentDraft(
                                    id = "d1",
                                    content = "Tighten this cut",
                                    anchor = ThreadAttachmentCommentAnchor.VideoTimestamp(7.0),
                                    images = emptyList(),
                                    createdAt = "2026-06-25T10:30:00.000Z",
                                )
                            )
                        ),
                    onOpenDraft = {},
                    onDeleteDraft = {},
                )
            }
        }

    private fun comment(id: String, senderType: String, senderName: String, content: String, videoSeconds: Double?) =
        ThreadAttachmentCommentItem(
            id = id,
            channelId = "thread",
            senderType = senderType,
            senderId = "$id-sender",
            senderName = senderName,
            content = content,
            createdAt = "2026-06-25T10:32:00Z",
            reactions = emptyList(),
            anchorLabel = videoSeconds?.let { ThreadAttachmentCommentAnchor.VideoTimestamp(it).label },
            anchor = videoSeconds?.let { ThreadAttachmentCommentAnchor.VideoTimestamp(it) },
        )
}
