package build.raft.app

import androidx.compose.ui.text.input.TextFieldValue
import build.raft.app.data.PlatformFile
import build.raft.app.data.ThreadApiResult
import build.raft.app.data.ThreadAttachmentCommentAnchor
import build.raft.app.data.ThreadAttachmentCommentDraft
import build.raft.app.data.ThreadAttachmentCommentDraftInput
import build.raft.app.data.ThreadAttachmentCommentDraftSendFailure
import build.raft.app.data.ThreadAttachmentCommentDraftSendResult
import build.raft.app.data.ThreadAttachmentCommentItem
import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.attachmentCommentImageChannelId
import build.raft.app.thread.ThreadAttachmentCommentComposerImage
import build.raft.app.thread.ThreadAttachmentCommentsDialogState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/**
 * Drafts of comments on a video (web slock#19524 / #19534, server slock#19516 at botiverse/slock
 * 94e8d5d5a): kept when the comments close, back in the box on a tap, sent as one batch, deleted
 * with Undo (or after a yes, with images); and the images of a comment's box (slock#19510).
 */
class RaftAttachmentCommentDraftsTest {
    private val video = RaftThreadAttachmentItem(id = "att-1", name = "cut.mp4", mimeType = "video/mp4")

    private fun draft(
        id: String,
        content: String = "words $id",
        time: Double? = null,
        images: List<String> = emptyList(),
        createdAt: String = "2026-12-19T10:00:00.000Z",
    ) = ThreadAttachmentCommentDraft(
        id = id,
        content = content,
        anchor = time?.let { ThreadAttachmentCommentAnchor.VideoTimestamp(it) },
        images = images.map { Attachment(id = AttachmentId(it), name = "$it.png", mimeType = "image/png", sizeBytes = 1, sizeLabel = "") },
        createdAt = createdAt,
    )

    private fun comment(id: String, time: Double?) =
        ThreadAttachmentCommentItem(
            id = id,
            channelId = "thread",
            senderType = "human",
            senderId = "u",
            senderName = "U",
            content = id,
            createdAt = "2026-12-19T09:00:00.000Z",
            reactions = emptyList(),
            anchor = time?.let { ThreadAttachmentCommentAnchor.VideoTimestamp(it) },
        )

    private class FakeGateway(var drafts: MutableList<ThreadAttachmentCommentDraft> = mutableListOf()) : RaftAttachmentCommentDraftsGateway {
        val saves = mutableListOf<Pair<String?, ThreadAttachmentCommentDraftInput>>()
        val deletes = mutableListOf<String>()
        val sends = mutableListOf<List<String>>()
        var loads = 0
        var loadAnswer: (() -> ThreadApiResult<List<ThreadAttachmentCommentDraft>>)? = null
        var saveAnswer: ((String?, ThreadAttachmentCommentDraftInput) -> ThreadApiResult<ThreadAttachmentCommentDraft>?)? = null
        var deleteAnswer: ThreadApiResult<Unit> = ThreadApiResult.Success(Unit)
        var sendAnswer: ((List<String>) -> ThreadApiResult<ThreadAttachmentCommentDraftSendResult>)? = null
        private var next = 0

        override suspend fun load(): ThreadApiResult<List<ThreadAttachmentCommentDraft>> {
            loads += 1
            return loadAnswer?.invoke() ?: ThreadApiResult.Success(drafts.toList())
        }

        override suspend fun save(draftId: String?, input: ThreadAttachmentCommentDraftInput): ThreadApiResult<ThreadAttachmentCommentDraft>? {
            saves += draftId to input
            saveAnswer?.let { return it(draftId, input) }
            val saved =
                ThreadAttachmentCommentDraft(
                    id = draftId ?: "new-${next++}",
                    content = input.content,
                    anchor = input.anchor,
                    images = input.attachmentIds.map { Attachment(id = AttachmentId(it), name = it, mimeType = "image/png", sizeBytes = 1, sizeLabel = "") },
                    createdAt = "2026-12-19T11:00:0$next.000Z",
                    mentions = input.mentions,
                )
            drafts.removeAll { it.id == saved.id }
            drafts += saved
            return ThreadApiResult.Success(saved)
        }

        override suspend fun delete(draftId: String): ThreadApiResult<Unit> {
            deletes += draftId
            if (deleteAnswer is ThreadApiResult.Success) drafts.removeAll { it.id == draftId }
            return deleteAnswer
        }

        override suspend fun send(draftIds: List<String>): ThreadApiResult<ThreadAttachmentCommentDraftSendResult> {
            sends += draftIds
            sendAnswer?.let { return it(draftIds) }
            drafts.removeAll { it.id in draftIds }
            return ThreadApiResult.Success(ThreadAttachmentCommentDraftSendResult(draftIds, "thread", null))
        }
    }

    private class Harness(scope: TestScope, val gateway: FakeGateway, box: ThreadAttachmentCommentsDialogState?) {
        var box: ThreadAttachmentCommentsDialogState? = box
        var posted = 0
        val notices = mutableListOf<RaftAttachmentCommentDraftNotice>()
        val controller =
            RaftAttachmentCommentDraftsController(
                attachmentId = "att-1",
                scope = scope,
                gateway = gateway,
                readBox = { this.box },
                writeBox = { this.box = it },
                onCommentsPosted = { posted += 1 },
                notify = { notices += it },
            )
    }

    private fun loadedBox(text: String = "", time: Double? = null) =
        ThreadAttachmentCommentsDialogState(
            attachment = video,
            status = "loaded",
            draft = TextFieldValue(text),
            pendingAnchor = time?.let { ThreadAttachmentCommentAnchor.VideoTimestamp(it) },
        )

    @Test
    fun draftsLoadInSendOrderAndTheListWaitsForThem() = runTest {
        val gateway = FakeGateway(mutableListOf(draft("late", time = 30.0), draft("loose"), draft("early", time = 2.0)))
        val h = Harness(this, gateway, loadedBox())
        h.controller.start()
        val waiting = assertNotNull(h.controller.drafts)
        assertTrue(attachmentCommentsListLoading(loadedBox(), waiting))
        advanceUntilIdle()
        val loaded = assertNotNull(h.controller.drafts)
        assertEquals(listOf("loose", "early", "late"), loaded.drafts?.map { it.id })
        assertFalse(attachmentCommentsListLoading(loadedBox(), loaded))
        // Not a video: nothing to wait for.
        assertFalse(attachmentCommentsListLoading(loadedBox(), null))
        assertTrue(attachmentCommentsListLoading(loadedBox().copy(status = "loading"), loaded))
    }

    /** A server before slock#19516 (production v1.75.1): the drafts stay hidden and nothing is saved, asked or shown. */
    @Test
    fun aServerWithoutDraftsHidesThemAndKeepsNothing() = runTest {
        val answers =
            listOf(
                ThreadApiResult.Failure(code = 404, errorBodyText = """{"error":"Not found"}"""),
                ThreadApiResult.Failure(code = 404, errorBodyText = "<html>Cannot GET</html>"),
                ThreadApiResult.Failure(code = 405, errorBodyText = null),
                ThreadApiResult.Failure(code = 501, errorBodyText = null),
                // A page where the list should be (an SPA fallback answering 200).
                ThreadApiResult.Failure(code = 200, contractCode = "thread_attachment_comment_drafts_contract_mismatch"),
            )
        answers.forEach { answer ->
            val gateway = FakeGateway().apply { loadAnswer = { answer } }
            val h = Harness(this, gateway, loadedBox("hello", time = 3.0))
            h.controller.start()
            advanceUntilIdle()
            val state = assertNotNull(h.controller.drafts, "$answer")
            assertTrue(state.answered, "$answer")
            assertFalse(state.supported, "$answer")
            assertFalse(state.loadFailed, "$answer")
            assertEquals(0, state.count)
            // The comments list doesn't wait for drafts.
            assertFalse(attachmentCommentsListLoading(loadedBox(), state), "$answer")
            // Closing keeps nothing (the box's words go as a comment, as before).
            h.controller.closeBox(h.box!!)
            // Send on the status line has nothing to send.
            h.controller.sendAll()
            advanceUntilIdle()
            assertTrue(gateway.saves.isEmpty(), "$answer")
            assertTrue(gateway.sends.isEmpty(), "$answer")
            assertTrue(h.notices.isEmpty(), "$answer")
            assertNull(h.controller.takeLeftover())
            assertNull(h.controller.drafts?.editingId)
            assertEquals(1, gateway.loads)
        }
    }

    @Test
    fun onlyAServerWithDraftsTakesACommentsImages() {
        val loaded = RaftAttachmentCommentDraftsState().withLoadedDrafts(emptyList())
        assertTrue(attachmentCommentTakesImages("channel-1", loaded))
        // Older server: its comment route ignores attachmentIds.
        assertFalse(attachmentCommentTakesImages("channel-1", RaftAttachmentCommentDraftsState().withDraftsLoadFailed(unsupported = true)))
        // Not answered yet, or the read failed: not offered until it answers.
        assertFalse(attachmentCommentTakesImages("channel-1", RaftAttachmentCommentDraftsState()))
        assertFalse(attachmentCommentTakesImages("channel-1", RaftAttachmentCommentDraftsState().withDraftsLoadFailed(unsupported = false)))
        assertFalse(attachmentCommentTakesImages("channel-1", null))
        // Nowhere to upload.
        assertFalse(attachmentCommentTakesImages(null, loaded))
        assertFalse(attachmentCommentTakesImages(" ", loaded))
    }

    /**
     * slock#19609: a comment's images must be uploaded to the conversation the commented file's
     * message is in (web `parentMessage.channelId`). In a reply thread the parent message, shown on
     * top, is in the parent channel, not the thread the composer writes to.
     */
    @Test
    fun aCommentsImagesUploadToTheFilesOwnConversation() {
        val onParent = RaftThreadAttachmentItem(id = "att-parent", name = "cut.mp4", mimeType = "video/mp4")
        val onReply = RaftThreadAttachmentItem(id = "att-reply", name = "take2.mp4", mimeType = "video/mp4")
        val parent = RaftThreadMessageItem(id = "m-parent", authorId = "u", authorName = "U", attachments = listOf(onParent))
        val reply = RaftThreadMessageItem(id = "m-reply", authorId = "u", authorName = "U", attachments = listOf(onReply))
        fun resolve(attachmentId: String, origin: RaftThreadMessageItem? = parent, timeline: String? = "thread-ch") =
            attachmentCommentImageChannelId(
                attachmentId = attachmentId,
                originMessage = origin,
                messages = listOf(reply),
                parentChannelId = "channel-general",
                timelineChannelId = timeline,
            )
        // The thread's parent message: its channel, not the thread.
        assertEquals("channel-general", resolve("att-parent"))
        // A reply: the thread.
        assertEquals("thread-ch", resolve("att-reply"))
        assertEquals("thread-ch", resolve(" att-reply "))
        // A channel's own message (no origin): the channel shown.
        assertEquals("channel-general", attachmentCommentImageChannelId("att-reply", null, listOf(reply), null, "channel-general"))
        // Not on screen, or the channel isn't known: no images rather than a guess.
        assertNull(resolve("att-elsewhere"))
        assertNull(resolve("att-reply", timeline = null))
        assertNull(attachmentCommentImageChannelId("att-parent", parent, emptyList(), " ", "thread-ch"))
        assertNull(resolve(""))
    }

    @Test
    fun aDroppedConnectionOrServerErrorIsNotAServerWithoutDrafts() {
        assertFalse(ThreadApiResult.Failure(code = 0).meansNoAttachmentCommentDrafts())
        assertFalse(ThreadApiResult.Failure(code = 500).meansNoAttachmentCommentDrafts())
        assertFalse(ThreadApiResult.Failure(code = 503).meansNoAttachmentCommentDrafts())
        assertTrue(ThreadApiResult.Failure(code = 404).meansNoAttachmentCommentDrafts())
        assertTrue(ThreadApiResult.Failure(code = 405).meansNoAttachmentCommentDrafts())
    }

    @Test
    fun aFailedFirstReadSaysSoAndALaterOneKeepsTheDrafts() {
        val first = RaftAttachmentCommentDraftsState().withDraftsLoadFailed(unsupported = false)
        assertTrue(first.loadFailed)
        assertTrue(first.answered)
        val later = RaftAttachmentCommentDraftsState().withLoadedDrafts(listOf(draft("a"))).withDraftsLoadFailed(unsupported = false)
        assertFalse(later.loadFailed)
        assertEquals(1, later.count)
    }

    @Test
    fun closingTheCommentsKeepsTheBoxAsADraftAtItsTime() = runTest {
        val gateway = FakeGateway()
        val h = Harness(this, gateway, loadedBox("  nice cut ", time = 12.5))
        h.controller.start()
        advanceUntilIdle()
        h.controller.closeBox(h.box!!)
        advanceUntilIdle()
        val (draftId, input) = gateway.saves.single()
        assertNull(draftId)
        assertEquals("nice cut", input.content)
        assertEquals(ThreadAttachmentCommentAnchor.VideoTimestamp(12.5), input.anchor)
        assertEquals(1, h.controller.drafts?.count)
        assertTrue(h.notices.isEmpty())
    }

    @Test
    fun closingAnEmptyBoxSavesNothing() = runTest {
        val gateway = FakeGateway()
        val h = Harness(this, gateway, loadedBox("   "))
        h.controller.start()
        advanceUntilIdle()
        h.controller.closeBox(h.box!!)
        advanceUntilIdle()
        assertTrue(gateway.saves.isEmpty())
    }

    @Test
    fun aCloseThatCouldNotSaveKeepsTheWordsForTheNextOpen() = runTest {
        val gateway = FakeGateway().apply { saveAnswer = { _, _ -> ThreadApiResult.Failure(code = 500, errorBodyText = null) } }
        val h = Harness(this, gateway, loadedBox("keep me"))
        h.controller.start()
        advanceUntilIdle()
        h.controller.closeBox(h.box!!)
        advanceUntilIdle()
        assertEquals(listOf<RaftAttachmentCommentDraftNotice>(RaftAttachmentCommentDraftNotice.SaveFailed()), h.notices)
        assertEquals("keep me", h.controller.takeLeftover()?.draft?.text)
        assertNull(h.controller.takeLeftover())
    }

    @Test
    fun openingADraftSavesTheBoxFirstThenPutsTheDraftInIt() = runTest {
        val saved = draft("d1", content = "old words", time = 4.0)
        val gateway = FakeGateway(mutableListOf(saved))
        val h = Harness(this, gateway, loadedBox("typing", time = 9.0))
        h.controller.start()
        advanceUntilIdle()
        h.controller.openDraft(saved)
        advanceUntilIdle()
        assertEquals("typing", gateway.saves.single().second.content)
        assertNull(gateway.saves.single().first)
        val box = assertNotNull(h.box)
        assertEquals("old words", box.draft.text)
        assertEquals(ThreadAttachmentCommentAnchor.VideoTimestamp(4.0), box.pendingAnchor)
        assertFalse(box.sending)
        assertEquals("d1", h.controller.drafts?.editingId)
        assertEquals(2, h.controller.drafts?.count)
    }

    @Test
    fun anOpenedDraftSavedUnchangedAsksNothingAndAnEditPutsIt() = runTest {
        val saved = draft("d1", content = "old words", time = 4.0)
        val gateway = FakeGateway(mutableListOf(saved))
        val h = Harness(this, gateway, loadedBox())
        h.controller.start()
        advanceUntilIdle()
        h.controller.openDraft(saved)
        advanceUntilIdle()
        assertIs<RaftAttachmentCommentBoxSave.Saved>(h.controller.saveBox(h.box!!))
        assertTrue(gateway.saves.isEmpty())

        // The comments closed and opened again: an empty box.
        h.box = loadedBox()
        h.controller.openDraft(saved)
        advanceUntilIdle()
        h.box = h.box!!.copy(draft = TextFieldValue("new words"))
        assertIs<RaftAttachmentCommentBoxSave.Saved>(h.controller.saveBox(h.box!!))
        assertEquals("d1", gateway.saves.single().first)
        assertEquals("new words", h.controller.drafts?.drafts?.single()?.content)
        assertNull(h.controller.drafts?.editingId)
    }

    @Test
    fun anEditOfADraftThatWentIsSavedAsANewOneWithoutItsImages() = runTest {
        val saved = draft("d1", content = "with image", images = listOf("img-held"))
        val gateway = FakeGateway(mutableListOf(saved))
        gateway.saveAnswer = { id, input ->
            if (id == "d1") {
                ThreadApiResult.Failure(code = 404, errorBodyText = """{"error":"Draft not found","code":"draft_not_found"}""")
            } else {
                ThreadApiResult.Success(draft("d2", content = input.content, images = input.attachmentIds))
            }
        }
        val h = Harness(this, gateway, loadedBox())
        h.controller.start()
        advanceUntilIdle()
        h.controller.openDraft(saved)
        advanceUntilIdle()
        h.box = h.box!!.copy(draft = TextFieldValue("changed"))
        val result = assertIs<RaftAttachmentCommentBoxSave.Saved>(h.controller.saveBox(h.box!!))
        assertEquals("d2", result.draft.id)
        assertEquals(listOf("d1", null), gateway.saves.map { it.first })
        assertEquals(emptyList(), gateway.saves.last().second.attachmentIds)
        assertEquals(listOf("d2"), h.controller.drafts?.drafts?.map { it.id })
        assertEquals(1, h.posted)
    }

    /**
     * slock#19609: a draft whose image was uploaded to another conversation is refused with 400
     * `attachment_not_found`. The words and images stay in the box, and the toast is the server's
     * own sentence (as the web shows it); a refusal without one says the generic text.
     */
    @Test
    fun aRefusedSaveKeepsTheBoxAndSaysTheServersSentence() = runTest {
        val sentence = "An image of this draft is no longer available. Add it again."
        val ready = ThreadAttachmentCommentComposerImage(localId = "l1", name = "a.png", mimeType = "image/png", attachmentId = "img-1")
        val other = draft("d1", content = "other words", time = 1.0)
        val gateway = FakeGateway(mutableListOf(other))
        gateway.saveAnswer = { _, _ ->
            ThreadApiResult.Failure(code = 400, errorBodyText = """{"error":"$sentence","code":"attachment_not_found"}""")
        }
        val box = loadedBox("my words", time = 7.0).copy(composerImages = listOf(ready))
        val h = Harness(this, gateway, box)
        h.controller.start()
        advanceUntilIdle()

        // Opening another draft saves the box first: refused, the box stays as it was.
        h.controller.openDraft(other)
        advanceUntilIdle()
        assertEquals(listOf("img-1"), gateway.saves.single().second.attachmentIds)
        assertEquals(listOf<RaftAttachmentCommentDraftNotice>(RaftAttachmentCommentDraftNotice.SaveFailed(sentence)), h.notices)
        assertEquals("my words", h.box?.draft?.text)
        assertEquals(listOf(ready), h.box?.composerImages)
        assertEquals(ThreadAttachmentCommentAnchor.VideoTimestamp(7.0), h.box?.pendingAnchor)
        assertFalse(h.box!!.sending)
        assertNull(h.controller.drafts?.editingId)
        assertEquals(listOf("d1"), h.controller.drafts?.drafts?.map { it.id })

        // Closing: refused too, the box's words and images wait for the next open.
        h.controller.closeBox(h.box!!)
        advanceUntilIdle()
        assertEquals(RaftAttachmentCommentDraftNotice.SaveFailed(sentence), h.notices.last())
        val leftover = assertNotNull(h.controller.takeLeftover())
        assertEquals("my words", leftover.draft.text)
        assertEquals(listOf(ready), leftover.composerImages)

        // Only a refusal (4xx) carries a sentence to show; a server error or a lost answer says the generic text.
        assertEquals(sentence, ThreadApiResult.Failure(code = 400, errorBodyText = """{"error":" $sentence ","code":"attachment_not_found"}""").refusalSentence())
        assertNull(ThreadApiResult.Failure(code = 500, errorBodyText = """{"error":"Internal error"}""").refusalSentence())
        assertNull(ThreadApiResult.Failure(code = 400, errorBodyText = "<html></html>").refusalSentence())
        assertNull(ThreadApiResult.Failure(code = 0).refusalSentence())
    }

    @Test
    fun sendSendsEveryDraftAsOneBatch() = runTest {
        val gateway = FakeGateway(mutableListOf(draft("b", time = 5.0), draft("a", time = 1.0)))
        val h = Harness(this, gateway, null)
        h.controller.start()
        advanceUntilIdle()
        h.controller.sendAll()
        advanceUntilIdle()
        assertEquals(listOf(listOf("a", "b")), gateway.sends)
        val state = assertNotNull(h.controller.drafts)
        assertEquals(0, state.count)
        assertFalse(state.sending)
        assertFalse(state.sendFailed)
        assertEquals(1, h.posted)
    }

    @Test
    fun aBatchThatStoppedKeepsTheRestAndSaysSo() = runTest {
        val gateway = FakeGateway(mutableListOf(draft("a", time = 1.0), draft("b", time = 2.0), draft("c", time = 3.0)))
        gateway.sendAnswer = { ids ->
            gateway.drafts.removeAll { it.id == "a" }
            ThreadApiResult.Success(
                ThreadAttachmentCommentDraftSendResult(
                    postedDraftIds = listOf("a"),
                    threadChannelId = "thread",
                    failed = ThreadAttachmentCommentDraftSendFailure("b", "attachment_not_found", "gone"),
                )
            ).also { assertEquals(listOf("a", "b", "c"), ids) }
        }
        val h = Harness(this, gateway, null)
        h.controller.start()
        advanceUntilIdle()
        h.controller.sendAll()
        advanceUntilIdle()
        val state = assertNotNull(h.controller.drafts)
        assertEquals(listOf("b", "c"), state.drafts?.map { it.id })
        assertTrue(state.sendFailed)
        assertEquals(1, h.posted)
        // The list is read again after a partial batch.
        assertEquals(2, gateway.loads)
    }

    @Test
    fun aBatchWithoutAnAnswerReadsBothListsAgain() = runTest {
        val gateway = FakeGateway(mutableListOf(draft("a")))
        gateway.sendAnswer = { ThreadApiResult.Failure(code = 0, errorBodyText = null) }
        val h = Harness(this, gateway, null)
        h.controller.start()
        advanceUntilIdle()
        h.controller.sendAll()
        advanceUntilIdle()
        assertTrue(h.controller.drafts!!.sendFailed)
        assertEquals(1, h.posted)
        assertEquals(2, gateway.loads)
    }

    @Test
    fun sendWithADraftInTheBoxSendsThatDraftAsItIsNow() = runTest {
        val saved = draft("d1", content = "before", time = 3.0)
        val other = draft("d2", time = 8.0)
        val gateway = FakeGateway(mutableListOf(saved, other))
        val h = Harness(this, gateway, loadedBox())
        h.controller.start()
        advanceUntilIdle()
        h.controller.openDraft(saved)
        advanceUntilIdle()
        h.box = h.box!!.copy(draft = TextFieldValue("after"))
        h.controller.sendEdited()
        advanceUntilIdle()
        assertEquals("d1" to "after", gateway.saves.single().let { it.first to it.second.content })
        assertEquals(listOf(listOf("d1")), gateway.sends)
        assertEquals("", h.box!!.draft.text)
        assertEquals(listOf("d2"), h.controller.drafts?.drafts?.map { it.id })
    }

    @Test
    fun deletingAWordsOnlyDraftGoesAtOnceWithUndo() = runTest {
        val saved = draft("d1", content = "oops", time = 2.0)
        val gateway = FakeGateway(mutableListOf(saved))
        val h = Harness(this, gateway, null)
        h.controller.start()
        advanceUntilIdle()
        h.controller.delete(saved)
        assertEquals(0, h.controller.drafts?.count)
        assertNull(h.controller.deleteAsked)
        advanceUntilIdle()
        assertEquals(listOf("d1"), gateway.deletes)
        val deleted = assertIs<RaftAttachmentCommentDraftNotice.Deleted>(h.notices.single())
        val undo = assertNotNull(deleted.undo)
        undo()
        advanceUntilIdle()
        val (id, input) = gateway.saves.single()
        assertNull(id)
        assertEquals("oops", input.content)
        assertEquals(ThreadAttachmentCommentAnchor.VideoTimestamp(2.0), input.anchor)
        assertEquals(1, h.controller.drafts?.count)
    }

    @Test
    fun deletingADraftWithImagesAsksFirstAndHasNoUndo() = runTest {
        val saved = draft("d1", images = listOf("img-1"))
        val gateway = FakeGateway(mutableListOf(saved))
        val h = Harness(this, gateway, null)
        h.controller.start()
        advanceUntilIdle()
        h.controller.delete(saved)
        assertEquals(saved, h.controller.deleteAsked)
        assertEquals(1, h.controller.drafts?.count)
        h.controller.dismissDelete()
        advanceUntilIdle()
        assertTrue(gateway.deletes.isEmpty())

        h.controller.delete(saved)
        h.controller.confirmDelete()
        advanceUntilIdle()
        assertEquals(listOf("d1"), gateway.deletes)
        assertNull(assertIs<RaftAttachmentCommentDraftNotice.Deleted>(h.notices.single()).undo)
    }

    @Test
    fun aDeleteThatFailedPutsTheDraftBack() = runTest {
        val saved = draft("d1")
        val gateway = FakeGateway(mutableListOf(saved)).apply { deleteAnswer = ThreadApiResult.Failure(code = 500, errorBodyText = null) }
        val h = Harness(this, gateway, null)
        h.controller.start()
        advanceUntilIdle()
        h.controller.delete(saved)
        advanceUntilIdle()
        assertEquals(listOf("d1"), h.controller.drafts?.drafts?.map { it.id })
        assertEquals(listOf<RaftAttachmentCommentDraftNotice>(RaftAttachmentCommentDraftNotice.DeleteFailed), h.notices)
    }

    @Test
    fun aSaveWaitsForTheBoxsUploads() = runTest {
        val gateway = FakeGateway()
        val uploading = ThreadAttachmentCommentComposerImage(localId = "l1", name = "a.png", mimeType = "image/png")
        val h = Harness(this, gateway, loadedBox().copy(composerImages = listOf(uploading)))
        h.controller.start()
        advanceUntilIdle()
        val upload = CompletableDeferred<String?>()
        h.controller.trackUpload("l1", upload)
        assertTrue(h.box!!.hasUploadingImages)
        assertFalse(h.box!!.canSendBox)
        h.controller.closeBox(h.box!!)
        advanceUntilIdle()
        assertTrue(gateway.saves.isEmpty())
        upload.complete("img-1")
        advanceUntilIdle()
        val input = gateway.saves.single().second
        assertEquals(listOf("img-1"), input.attachmentIds)
        // Images only: stored with the placeholder the server and web use.
        assertEquals("[1 attachment]", input.content)
    }

    @Test
    fun theBoxSendsWordsOrReadyImagesAndNeverAFailedOne() {
        val ready = ThreadAttachmentCommentComposerImage(localId = "l1", name = "a.png", mimeType = "image/png", attachmentId = "img-1")
        val failed = ThreadAttachmentCommentComposerImage(localId = "l2", name = "b.png", mimeType = "image/png", failed = true)
        assertFalse(loadedBox("  ").canSendBox)
        assertTrue(loadedBox("hi").canSendBox)
        assertTrue(loadedBox().copy(composerImages = listOf(ready)).canSendBox)
        assertFalse(loadedBox("hi").copy(composerImages = listOf(ready, failed)).canSendBox)
        assertEquals("[2 attachments]", loadedBox().copy(composerImages = listOf(ready, ready.copy(localId = "l3", attachmentId = "img-2"))).boxContent())
        assertEquals("hi", loadedBox(" hi ").copy(composerImages = listOf(ready)).boxContent())
    }

    @Test
    fun aDraftBackInTheBoxBringsItsImagesHeldByIt() {
        val saved = draft("d1", content = "[1 attachment]", images = listOf("img-1"), time = 7.0)
        val box = loadedBox("ignored").withDraftInBox(saved)
        assertEquals("", box.draft.text)
        assertEquals(listOf("img-1"), box.readyImageIds)
        assertTrue(box.composerImages.single().heldByDraft)
        assertTrue(saved.isSavedAs(box.draftInput(saved)))
        val empty = box.withEmptyBox()
        assertTrue(empty.boxIsEmpty)
        assertNull(empty.pendingAnchor)
    }

    @Test
    fun aCommentTakesImagesOnlyNeverSvgAndAtMostFour() {
        fun file(name: String, mime: String?) = PlatformFile(id = name, fileName = name, mimeType = mime)
        val picked =
            listOf(
                file("a.png", "image/png"),
                file("b.svg", "image/svg+xml"),
                file("c.pdf", "application/pdf"),
                file("d.jpg", null),
                file("e.heic", "image/heic"),
                file("f.gif", "image/gif"),
            )
        val admission = admitAttachmentCommentImages(picked, inBox = 1)
        assertEquals(listOf("a.png", "d.jpg", "e.heic"), admission.admitted.map { it.fileName })
        assertEquals(2, admission.notImages)
        assertEquals(1, admission.overLimit)
        assertEquals(0, admitAttachmentCommentImages(picked, inBox = 4).admitted.size)
    }

    @Test
    fun draftsSitAmongTheCommentsByTime() {
        val rows =
            attachmentCommentRows(
                comments = listOf(comment("c10", 10.0), comment("cLoose", null), comment("c2", 2.0)),
                drafts = listOf(draft("d5", time = 5.0), draft("dLoose")),
            )
        assertEquals(listOf("cLoose", "draft:dLoose", "c2", "draft:d5", "c10"), rows.map { it.key })
    }

    @Test
    fun aDraftsExcerptIsItsWordsElseItsTime() {
        assertEquals("short", attachmentCommentDraftExcerpt(draft("d", content = "short"), { "at $it" }, "Draft"))
        val long = "x".repeat(60)
        assertEquals("x".repeat(40) + "…", attachmentCommentDraftExcerpt(draft("d", content = long), { "at $it" }, "Draft"))
        assertEquals("at 0:07.000", attachmentCommentDraftExcerpt(draft("d", content = "[1 attachment]", images = listOf("i"), time = 7.0), { "at $it" }, "Draft"))
        assertEquals("Draft", attachmentCommentDraftExcerpt(draft("d", content = "[1 attachment]", images = listOf("i")), { "at $it" }, "Draft"))
    }
}
