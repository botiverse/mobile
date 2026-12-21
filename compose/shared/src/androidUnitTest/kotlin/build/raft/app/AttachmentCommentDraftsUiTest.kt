package build.raft.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.ThreadAttachmentCommentAnchor
import build.raft.app.data.ThreadAttachmentCommentDraft
import build.raft.app.data.ThreadAttachmentCommentItem
import build.raft.app.data.ThreadAttachmentCommentsPage
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadAttachmentCommentComposerImage
import build.raft.app.thread.ThreadAttachmentCommentsDialogState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The comments box with drafts on a real composition: the box's images sit above it (slock#19530),
 * drafts show among the comments only once they loaded (slock#19534), and the status line under the
 * video counts them and sends them (slock#19524).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AttachmentCommentDraftsUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val video = RaftThreadAttachmentItem(id = "att-1", name = "cut.mp4", mimeType = "video/mp4")

    private val loaded =
        ThreadAttachmentCommentsDialogState(
            attachment = video,
            status = "loaded",
            page = ThreadAttachmentCommentsPage(comments = emptyList(), threadChannelId = "thread", viewer = null),
        )

    private val draft =
        ThreadAttachmentCommentDraft(
            id = "d1",
            content = "tighten this cut",
            anchor = ThreadAttachmentCommentAnchor.VideoTimestamp(7.0),
            images = emptyList(),
            createdAt = "2026-12-19T10:00:00.000Z",
        )

    @Test
    fun theBoxsImagesSitAboveIt() =
        runRobolectricComposeUiTest {
            var added = 0
            val removed = mutableListOf<String>()
            setContent {
                RaftAttachmentCommentsPanel(
                    state =
                        loaded.copy(
                            composerImages =
                                listOf(
                                    ThreadAttachmentCommentComposerImage(localId = "l1", name = "a.png", mimeType = "image/png"),
                                    ThreadAttachmentCommentComposerImage(localId = "l2", name = "b.png", mimeType = "image/png", failed = true),
                                )
                        ),
                    onDraftChange = {},
                    onRetry = {},
                    onSend = {},
                    modifier = Modifier.fillMaxSize(),
                    onAddImage = { added += 1 },
                    onRemoveImage = { removed += it },
                )
            }
            val images = onNodeWithTag(AttachmentCommentComposerImagesTestTag, useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
            val box = onNodeWithTag(AttachmentCommentComposerTestTag, useUnmergedTree = true).getBoundsInRoot()
            assertTrue(images.bottom <= box.top, "images $images above box $box")
            onNodeWithTag(AttachmentCommentAddImageTestTag).performClick()
            assertEquals(1, added)
            onNodeWithContentDescription("Remove b.png").performClick()
            assertEquals(listOf("l2"), removed)
        }

    @Test
    fun theBoxTakesNoMoreThanFourImages() =
        runRobolectricComposeUiTest {
            var added = 0
            setContent {
                RaftAttachmentCommentsPanel(
                    state =
                        loaded.copy(
                            composerImages =
                                (1..4).map {
                                    ThreadAttachmentCommentComposerImage(localId = "l$it", name = "$it.png", mimeType = "image/png", attachmentId = "img-$it")
                                }
                        ),
                    onDraftChange = {},
                    onRetry = {},
                    onSend = {},
                    modifier = Modifier.fillMaxSize(),
                    onAddImage = { added += 1 },
                    onRemoveImage = {},
                )
            }
            onNodeWithTag(AttachmentCommentAddImageTestTag).performClick()
            assertEquals(0, added)
        }

    @Test
    fun draftsShowAmongTheCommentsOnceTheyLoaded() =
        runRobolectricComposeUiTest {
            val opened = mutableListOf<String>()
            var shown by mutableStateOf(RaftAttachmentCommentDraftsState())
            setContent {
                RaftAttachmentCommentsPanel(
                    state = loaded,
                    onDraftChange = {},
                    onRetry = {},
                    onSend = {},
                    modifier = Modifier.fillMaxSize(),
                    drafts = shown,
                    onOpenDraft = { opened += it.id },
                    onDeleteDraft = {},
                )
            }
            onAllNodesWithTag(AttachmentCommentDraftRowTestTag, useUnmergedTree = true).assertCountEquals(0)
            shown = shown.withLoadedDrafts(listOf(draft))
            waitForIdle()
            onAllNodesWithTag(AttachmentCommentDraftRowTestTag, useUnmergedTree = true).assertCountEquals(1)
            onNodeWithText("Draft · only you see it", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("tighten this cut", substring = true, useUnmergedTree = true).assertIsDisplayed()
            val row = onNodeWithTag(AttachmentCommentDraftRowTestTag, useUnmergedTree = true).getBoundsInRoot()
            val delete = onNodeWithContentDescription("Delete draft", substring = true, useUnmergedTree = true).getBoundsInRoot()
            assertTrue((row.right - delete.right).value <= 16f, "Delete $delete ends the name's line in $row")
            onNodeWithTag(AttachmentCommentDraftRowTestTag, useUnmergedTree = true).performClick()
            assertEquals(listOf("d1"), opened)
        }

    @Test
    fun aCommentIsAMessageRowAndOnlyAPinnedOneHasAChip() =
        runRobolectricComposeUiTest {
            val pinned =
                ThreadAttachmentCommentItem(
                    id = "c1",
                    channelId = "thread",
                    senderType = "user",
                    senderId = "u1",
                    senderName = "Artea",
                    content = "tighten this cut",
                    createdAt = "2026-06-25T10:32:00Z",
                    reactions = emptyList(),
                    anchorLabel = "0:07",
                )
            setContent {
                RaftAttachmentCommentsPanel(
                    state = loaded.copy(page = loaded.page?.copy(comments = listOf(pinned, pinned.copy(id = "c2", senderName = "Kate", anchorLabel = null)))),
                    onDraftChange = {},
                    onRetry = {},
                    onSend = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
            val avatar = onAllNodesWithTag(AttachmentCommentAvatarTestTag, useUnmergedTree = true)[0].getBoundsInRoot()
            val name = onNodeWithText("Artea", useUnmergedTree = true).getBoundsInRoot()
            val time = onAllNodesWithTag(AttachmentCommentTimeTestTag, useUnmergedTree = true)[0].getBoundsInRoot()
            val place = onNodeWithText("0:07", useUnmergedTree = true).getBoundsInRoot()
            assertEquals(35f, (avatar.right - avatar.left).value, 0.5f, "the avatar's width")
            assertEquals(12f, (name.left - avatar.right).value, 0.5f, "from the avatar to the name")
            assertEquals(6f, (time.left - name.right).value, 1f, "the time comes right after the name")
            assertTrue(place.top >= name.bottom && place.left > avatar.right, "the place $place is under the name $name, beside the avatar $avatar")
            // The head names the file; a comment on the whole file doesn't repeat it.
            onAllNodesWithText("cut.mp4", useUnmergedTree = true).assertCountEquals(1)
        }

    @Test
    fun theStatusLineCountsTheDraftsAndSendsThem() =
        runRobolectricComposeUiTest {
            var sends = 0
            var shown by mutableStateOf(RaftAttachmentCommentDraftsState().withLoadedDrafts(listOf(draft, draft.copy(id = "d2"))))
            setContent {
                RaftAttachmentCommentDraftStatusLine(state = shown, onSend = { sends += 1 }, onRetryLoad = {})
            }
            onNodeWithText("2 unsent drafts").assertIsDisplayed()
            onNodeWithText("Send").assertIsEnabled().performClick()
            assertEquals(1, sends)
            shown = shown.copy(sendFailed = true)
            waitForIdle()
            onNodeWithText("Couldn't send drafts").assertIsDisplayed()
            onNodeWithText("Retry").performClick()
            assertEquals(2, sends)
            shown = RaftAttachmentCommentDraftsState().withLoadedDrafts(emptyList())
            waitForIdle()
            onAllNodesWithTag(AttachmentCommentDraftStatusTestTag).assertCountEquals(0)
            // A server without drafts (before slock#19516): no line, no error.
            shown = RaftAttachmentCommentDraftsState().withDraftsLoadFailed(unsupported = true)
            waitForIdle()
            onAllNodesWithTag(AttachmentCommentDraftStatusTestTag).assertCountEquals(0)
        }
}
