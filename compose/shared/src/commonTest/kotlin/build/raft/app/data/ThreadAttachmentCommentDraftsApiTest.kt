package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.network.MultipartFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Shapes from botiverse/slock 94e8d5d5a (slock#19516), packages/server/src/routes/attachments.ts
// `/attachments/:id/comment-drafts` and services/attachmentCommentDraftService.ts.
class ThreadAttachmentCommentDraftsApiTest {
    @Test
    fun draftsListParsesImagesAnchorAndMentions() = runTest {
        val network = DraftsNetwork(
            answer = HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"drafts":[
                      {"id":"d1","content":"nice cut","mentions":[{"type":"user","id":"u1"}],
                       "anchor":{"type":"video-timestamp","data":{"time":12.5}},
                       "images":[{"id":"img-1","filename":"a.png","mimeType":"image/png","sizeBytes":10,"width":4,"height":3,
                                  "thumbnailUrl":"https://cdn/t.png","url":"https://cdn/a.png"},
                                 {"id":"img-2","filename":"b.jpg","mimeType":"image/jpeg","sizeBytes":11,"width":null,"height":null,
                                  "thumbnailUrl":null,"url":"https://cdn/b.jpg"}],
                       "createdAt":"2026-12-19T10:00:00.000Z","updatedAt":"2026-12-19T10:00:00.000Z","expiresAt":"2027-01-18T10:00:00.000Z"},
                      {"id":"d2","content":"[1 attachment]","mentions":[],"anchor":null,"images":[],
                       "createdAt":"2026-12-19T10:01:00.000Z","updatedAt":"2026-12-19T10:01:00.000Z","expiresAt":"2027-01-18T10:01:00.000Z"},
                      {"id":" ","content":"no id","images":[],"createdAt":""}
                    ]}"""
            )
        )
        val api = RaftThreadApiClient(NetworkRaftThreadApi(network))

        val drafts = assertIs<ThreadApiResult.Success<List<ThreadAttachmentCommentDraft>>>(api.attachmentCommentDrafts("att-1")).data

        assertEquals("GET attachments/att-1/comment-drafts body=", network.calls.single())
        assertEquals(listOf("d1", "d2"), drafts.map { it.id })
        val first = drafts[0]
        assertEquals(ThreadAttachmentCommentAnchor.VideoTimestamp(12.5), first.anchor)
        assertEquals(listOf("img-1", "img-2"), first.images.map { it.id.value })
        assertEquals("https://cdn/t.png", first.images[0].thumbnailUrl)
        assertEquals("https://cdn/a.png", first.images[0].rasterPreviewUrl)
        // No thumbnail: the image itself.
        assertEquals("https://cdn/b.jpg", first.images[1].thumbnailUrl)
        assertEquals(1, first.mentions.size)
        assertNull(drafts[1].anchor)
    }

    @Test
    fun saveCreatesWithPostAndEditsWithPut() = runTest {
        val draft =
            """{"draft":{"id":"d1","content":"hi","mentions":[],"anchor":null,"images":[],
               "createdAt":"2026-12-19T10:00:00.000Z","updatedAt":"2026-12-19T10:00:00.000Z","expiresAt":"2027-01-18T10:00:00.000Z"}}"""
        val network = DraftsNetwork(answer = HomeNetworkResponse(code = 201, bodyText = draft))
        val api = RaftThreadApiClient(NetworkRaftThreadApi(network))
        val input =
            ThreadAttachmentCommentDraftInput(
                content = "hi",
                anchor = ThreadAttachmentCommentAnchor.VideoTimestamp(3.0),
                attachmentIds = listOf("img-1", " "),
            )

        assertEquals("d1", assertIs<ThreadApiResult.Success<ThreadAttachmentCommentDraft>>(api.saveAttachmentCommentDraft("att-1", null, input)).data.id)
        assertIs<ThreadApiResult.Success<ThreadAttachmentCommentDraft>>(api.saveAttachmentCommentDraft("att-1", "d1", input))

        assertTrue(network.calls[0].startsWith("POST attachments/att-1/comment-drafts body="))
        assertTrue(network.calls[1].startsWith("PUT attachments/att-1/comment-drafts/d1 body="))
        val body = Json.parseToJsonElement(network.calls[0].substringAfter("body=")).jsonObject
        assertEquals("hi", body.getValue("content").jsonPrimitive.content)
        assertEquals(listOf("img-1"), body.getValue("attachmentIds").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("video-timestamp", body.getValue("anchor").jsonObject.getValue("type").jsonPrimitive.content)
        // Nobody mentioned: not sent.
        assertFalse("mentions" in body)
    }

    @Test
    fun draftBodyOmitsEmptyOptionalsAndKeepsMentions() {
        val bare = Json.parseToJsonElement(buildSharedAttachmentCommentDraftBody(ThreadAttachmentCommentDraftInput("x", null))).jsonObject
        assertEquals(setOf("content"), bare.keys)
        val mention = Json.parseToJsonElement("""{"type":"user","id":"u1"}""")
        val withMentions =
            Json.parseToJsonElement(
                buildSharedAttachmentCommentDraftBody(ThreadAttachmentCommentDraftInput("x", null, mentions = listOf(mention)))
            ).jsonObject
        assertEquals(listOf(mention), withMentions.getValue("mentions").jsonArray.toList())
    }

    @Test
    fun sendPostsTheBatchAndReadsWhereItStopped() = runTest {
        val network = DraftsNetwork(
            answer = HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"posted":[{"draftId":"d1","message":{"id":"m1","content":"a"}}],"threadChannelId":"thread-1",
                        "failed":{"draftId":"d2","code":"attachment_not_found","error":"Image is gone"}}"""
            )
        )
        val api = RaftThreadApiClient(NetworkRaftThreadApi(network))

        val result =
            assertIs<ThreadApiResult.Success<ThreadAttachmentCommentDraftSendResult>>(
                api.sendAttachmentCommentDrafts("att-1", listOf("d1", "d2", "d3"))
            ).data

        assertEquals("""POST attachments/att-1/comment-drafts/send body={"draftIds":["d1","d2","d3"]}""", network.calls.single())
        assertEquals(listOf("d1"), result.postedDraftIds)
        assertEquals("thread-1", result.threadChannelId)
        assertEquals(ThreadAttachmentCommentDraftSendFailure("d2", "attachment_not_found", "Image is gone"), result.failed)
    }

    @Test
    fun sendWithNothingFailedReadsNullFailure() = runTest {
        val network = DraftsNetwork(
            answer = HomeNetworkResponse(code = 200, bodyText = """{"posted":[{"draftId":"d1","message":{}}],"threadChannelId":"t","failed":null}""")
        )
        val result =
            assertIs<ThreadApiResult.Success<ThreadAttachmentCommentDraftSendResult>>(
                RaftThreadApiClient(NetworkRaftThreadApi(network)).sendAttachmentCommentDrafts("att-1", listOf("d1"))
            ).data
        assertNull(result.failed)
    }

    @Test
    fun deleteAndGoneDraft() = runTest {
        val network = DraftsNetwork(
            answer = HomeNetworkResponse(
                code = 404,
                bodyText = null,
                errorBodyText = """{"error":"Draft not found","code":"draft_not_found"}"""
            )
        )
        val failure =
            assertIs<ThreadApiResult.Failure>(RaftThreadApiClient(NetworkRaftThreadApi(network)).deleteAttachmentCommentDraft("att-1", "d9"))
        assertEquals("DELETE attachments/att-1/comment-drafts/d9 body=", network.calls.single())
        assertTrue(failure.isAttachmentCommentDraftGone())
        // A server without drafts answers 404 too, but not `draft_not_found`.
        assertFalse(ThreadApiResult.Failure(code = 404, errorBodyText = "not found").isAttachmentCommentDraftGone())
    }

    /** Production before slock#19516: no drafts route. The failure says so (a 404, or not the list's shape). */
    @Test
    fun aServerWithoutDraftsAnswersAFailureNotAnEmptyList() = runTest {
        val notFound =
            RaftThreadApiClient(NetworkRaftThreadApi(DraftsNetwork(HomeNetworkResponse(code = 404, bodyText = null, errorBodyText = "Cannot GET"))))
                .attachmentCommentDrafts("att-1")
        assertEquals(404, assertIs<ThreadApiResult.Failure>(notFound).code)
        val page =
            RaftThreadApiClient(NetworkRaftThreadApi(DraftsNetwork(HomeNetworkResponse(code = 200, bodyText = "<!doctype html><html></html>"))))
                .attachmentCommentDrafts("att-1")
        assertEquals("thread_attachment_comment_drafts_contract_mismatch", assertIs<ThreadApiResult.Failure>(page).contractCode)
        val otherShape =
            RaftThreadApiClient(NetworkRaftThreadApi(DraftsNetwork(HomeNetworkResponse(code = 200, bodyText = """{"ok":true}"""))))
                .attachmentCommentDrafts("att-1")
        assertEquals("thread_attachment_comment_drafts_contract_mismatch", assertIs<ThreadApiResult.Failure>(otherShape).contractCode)
    }

    @Test
    fun commentWithImagesSendsTheirIds() = runTest {
        val network = DraftsNetwork(answer = HomeNetworkResponse(code = 200, bodyText = """{"ok":true}"""))
        RaftThreadApiClient(NetworkRaftThreadApi(network))
            .sendAttachmentCommentWithImages("att-1", "[2 attachments]", null, listOf("img-1", "img-2"))
        val call = network.calls.single()
        assertTrue(call.startsWith("POST attachments/att-1/comments body="), call)
        val body = Json.parseToJsonElement(call.substringAfter("body=")).jsonObject
        assertEquals(JsonPrimitive("[2 attachments]"), body.getValue("content"))
        assertEquals(listOf("img-1", "img-2"), body.getValue("attachmentIds").jsonArray.map { it.jsonPrimitive.content })
        val plain = Json.parseToJsonElement(buildSharedAttachmentCommentBody("x", null)).jsonObject
        assertFalse("attachmentIds" in plain)
    }

    private class DraftsNetwork(private val answer: HomeNetworkResponse) : RaftNetworkClient {
        val calls = mutableListOf<String>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            calls += "$method ${path.trim('/')} body=${bodyText.orEmpty()}"
            return answer
        }

        override suspend fun uploadAttachments(
            priority: DataRequestPriority,
            channelId: ChannelId,
            files: List<MultipartFile>
        ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)
    }
}
