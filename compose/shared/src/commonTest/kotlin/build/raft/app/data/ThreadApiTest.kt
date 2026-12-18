package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.network.MultipartFile
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking

class ThreadApiTest {
    @Test
    fun attachmentCommentsFailureParsesOnlyCanonicalErrorEnvelope() {
        assertEquals(
            ThreadAttachmentCommentsFailureProjection(
                errorCode = "attachment_comments_disabled",
                serverMessage = "Attachment comments are not enabled on this server"
            ),
            ThreadApiResult.Failure(
                code = 403,
                errorBodyText =
                    """{"error":"Attachment comments are not enabled on this server","code":"attachment_comments_disabled"}"""
            ).toThreadAttachmentCommentsFailureProjection()
        )
        assertEquals(
            ThreadAttachmentCommentsFailureProjection(
                errorCode = "http_500",
                serverMessage = "Failed to load comments"
            ),
            ThreadApiResult.Failure(
                code = 500,
                errorBodyText = """{"error":"Failed to load comments"}"""
            ).toThreadAttachmentCommentsFailureProjection()
        )
    }

    @Test
    fun attachmentCommentsFailureRejectsAliasesMalformedPlainAndEmptyBodies() {
        listOf(
            """{"message":"must not be guessed","errorCode":"wrong_alias"}""",
            "{",
            "plain failure",
            "   ",
            """{"error":" ","code":" "}"""
        ).forEach { body ->
            assertEquals(
                ThreadAttachmentCommentsFailureProjection(
                    errorCode = "http_400",
                    serverMessage = null
                ),
                ThreadApiResult.Failure(
                    code = 400,
                    errorBodyText = body
                ).toThreadAttachmentCommentsFailureProjection(),
                body
            )
        }
    }

    @Test
    fun threadFailureProjectionPreservesCanonicalErrorTextVerbatim() {
        val exactReason = "  添付コメントは監査ポリシーで拒否されました  "

        val projection =
            ThreadApiResult.Failure(
                code = 403,
                errorBodyText = """{"error":"$exactReason","code":"attachment_comments_forbidden"}"""
            ).toThreadAttachmentCommentsFailureProjection()

        assertEquals("attachment_comments_forbidden", projection.errorCode)
        assertEquals(exactReason, projection.serverMessage)
    }

    @Test
    fun channelMessagesAcceptsCanonicalUpstreamWrapperOnly() = runBlocking {
        val api =
            RaftThreadApiClient(
                FakeThreadNetworkApi(
                    channelMessagesBody =
                        """
                        {"messages":[{"id":"m1","content":"hello","seq":1}],"historyLimited":false}
                        """.trimIndent()
                )
            )

        val result = api.channelMessages("channel-1")

        val page = assertIs<ThreadApiResult.Success<ThreadMessagesPage>>(result).data
        assertEquals(1, page.messageCount)
        assertEquals(false, page.canLoadMoreBefore)
    }

    @Test
    fun channelMessagesRejectsLegacyNestedDataWrapper() = runBlocking {
        val api =
            RaftThreadApiClient(
                FakeThreadNetworkApi(
                    channelMessagesBody =
                        """
                        {"data":{"messages":[{"id":"m1","content":"hello","seq":1}]}}
                        """.trimIndent()
                )
            )

        val result = api.channelMessages("channel-1")

        assertEquals("thread_messages_contract_mismatch", assertIs<ThreadApiResult.Failure>(result).contractCode)
    }

    @Test
    fun attachmentOpenTargetRequiresCanonicalUrlField() = runBlocking {
        val api = RaftThreadApiClient(FakeThreadNetworkApi(attachmentUrlBody = """{"url":"https://cdn.slock.ai/a.png","expiresAt":null}"""))

        val result = api.attachmentUrl(DataRequestPriority.Visible, "att-1")

        assertEquals("https://cdn.slock.ai/a.png", assertIs<ThreadApiResult.Success<ThreadAttachmentOpenTarget>>(result).data.url)
    }

    @Test
    fun attachmentOpenTargetRejectsDownloadUrlAlias() = runBlocking {
        val api = RaftThreadApiClient(FakeThreadNetworkApi(attachmentUrlBody = """{"downloadUrl":"https://cdn.slock.ai/a.png"}"""))

        val result = api.attachmentUrl(DataRequestPriority.Visible, "att-1")

        assertEquals("thread_attachment_url_contract_mismatch", assertIs<ThreadApiResult.Failure>(result).contractCode)
    }

    @Test
    fun attachmentCommentsParseCanonicalPayload() = runBlocking {
        val api =
            RaftThreadApiClient(
                FakeThreadNetworkApi(
                    attachmentCommentsBody =
                        """
                        {
                          "threadChannelId": "thread-comments",
                          "viewer": {"canComment": true, "reason": "ok"},
                          "comments": [
                            {
                              "id": "comment-1",
                              "channelId": "thread-comments",
                              "senderType": "user",
                              "senderId": "u1",
                              "senderName": "Artin",
                              "content": "Please revise this section",
                              "createdAt": "2026-06-20T01:00:00Z",
                              "reactions": [{"emoji": "✅", "reactorType": "user", "reactorId": "u2"}],
                              "anchor": {"type": "text", "data": {"label": "line 12"}}
                            }
                          ]
                        }
                        """.trimIndent()
                )
            )

        val result = api.attachmentComments("att-1")

        val page = assertIs<ThreadApiResult.Success<ThreadAttachmentCommentsPage>>(result).data
        assertEquals("thread-comments", page.threadChannelId)
        assertEquals(true, page.viewer?.canComment)
        val comment = page.comments.single()
        assertEquals("comment-1", comment.id)
        assertEquals("line 12", comment.anchorLabel)
        assertEquals("✅", comment.reactions.single().emoji)
        assertEquals(emptyList(), comment.attachments)
    }

    @Test
    fun attachmentCommentsParseAttachmentsAndImageOnlyCommentsAndOlderServerBackCompat() = runBlocking {
        val api =
            RaftThreadApiClient(
                FakeThreadNetworkApi(
                    attachmentCommentsBody =
                        """
                        {
                          "threadChannelId": "thread-comments",
                          "viewer": {"canComment": true, "reason": "ok"},
                          "comments": [
                            {
                              "id": "comment-with-images",
                              "channelId": "thread-comments",
                              "senderType": "user",
                              "senderId": "u1",
                              "senderName": "Scout",
                              "content": "Compare these frames",
                              "createdAt": "2026-12-18T19:00:00Z",
                              "reactions": [],
                              "attachments": [
                                {
                                  "id": "img-1",
                                  "filename": "frame-1.png",
                                  "mimeType": "image/png",
                                  "sizeBytes": 12345,
                                  "width": 800,
                                  "height": 600,
                                  "thumbnailUrl": "https://cdn.example/img-1-thumb.webp",
                                  "hasThumbnail": true
                                },
                                {
                                  "id": "img-2",
                                  "filename": "frame-2.jpg",
                                  "mimeType": "image/jpeg",
                                  "sizeBytes": 23456,
                                  "width": 1280,
                                  "height": 720
                                },
                                {
                                  "id": "img-3",
                                  "filename": "frame-3.webp",
                                  "mimeType": "image/webp",
                                  "sizeBytes": 34567,
                                  "rasterPreviewUrl": "https://cdn.example/img-3-raster.png"
                                },
                                {
                                  "id": "img-4",
                                  "filename": "frame-4.gif",
                                  "mimeType": "image/gif",
                                  "sizeBytes": 45678
                                }
                              ]
                            },
                            {
                              "id": "comment-image-only-empty",
                              "channelId": "thread-comments",
                              "senderType": "user",
                              "senderId": "u2",
                              "senderName": "Artin",
                              "content": "",
                              "createdAt": "2026-12-18T19:01:00Z",
                              "reactions": [],
                              "attachments": [
                                {
                                  "id": "img-only-1",
                                  "filename": "shot.png",
                                  "mimeType": "image/png",
                                  "sizeBytes": 999
                                }
                              ]
                            },
                            {
                              "id": "comment-image-only-placeholder",
                              "channelId": "thread-comments",
                              "senderType": "user",
                              "senderId": "u2",
                              "senderName": "Artin",
                              "content": "[1 attachment]",
                              "createdAt": "2026-12-18T19:02:00Z",
                              "reactions": [],
                              "attachments": [
                                {
                                  "id": "img-only-2",
                                  "filename": "shot2.png",
                                  "mimeType": "image/png",
                                  "sizeBytes": 1000
                                }
                              ]
                            },
                            {
                              "id": "comment-legacy-null",
                              "channelId": "thread-comments",
                              "senderType": "user",
                              "senderId": "u3",
                              "senderName": "Legacy",
                              "content": "Older server without attachments",
                              "createdAt": "2026-12-18T19:03:00Z",
                              "reactions": [],
                              "attachments": null
                            }
                          ]
                        }
                        """.trimIndent()
                )
            )

        val page = assertIs<ThreadApiResult.Success<ThreadAttachmentCommentsPage>>(api.attachmentComments("att-1")).data
        assertEquals(4, page.comments.size)

        val withImages = page.comments[0]
        assertEquals(listOf("img-1", "img-2", "img-3", "img-4"), withImages.attachments.map { it.id.value })
        val first = withImages.attachments[0]
        assertEquals("frame-1.png", first.name)
        assertEquals("image/png", first.mimeType)
        assertEquals(12345L, first.sizeBytes)
        assertEquals(800, first.width)
        assertEquals(600, first.height)
        assertEquals("https://cdn.example/img-1-thumb.webp", first.thumbnailUrl)
        assertEquals(true, first.hasThumbnail)
        assertEquals("https://cdn.example/img-3-raster.png", withImages.attachments[2].rasterPreviewUrl)

        val emptyContent = page.comments[1]
        assertEquals("comment-image-only-empty", emptyContent.id)
        assertEquals("", emptyContent.content)
        assertEquals(listOf("img-only-1"), emptyContent.attachments.map { it.id.value })

        val placeholderContent = page.comments[2]
        assertEquals("[1 attachment]", placeholderContent.content)
        assertEquals(listOf("img-only-2"), placeholderContent.attachments.map { it.id.value })

        val legacyNull = page.comments[3]
        assertEquals(emptyList(), legacyNull.attachments)
    }

    @Test
    fun attachmentCommentAnchorsUseWebSectionAndLineLabels() = runBlocking {
        val api =
            RaftThreadApiClient(
                FakeThreadNetworkApi(
                    attachmentCommentsBody =
                        """
                        {
                          "threadChannelId": "thread-comments",
                          "viewer": {"canComment": true, "reason": "ok"},
                          "comments": [
                            {"id": "c1", "channelId": "t", "senderType": "user", "senderId": "u1", "senderName": "A",
                             "content": "x", "createdAt": "2026-06-20T01:00:00Z", "reactions": [],
                             "anchor": {"type": "md-section", "data": {"headingId": "intro", "headingTitle": "Intro"}}},
                            {"id": "c2", "channelId": "t", "senderType": "user", "senderId": "u1", "senderName": "A",
                             "content": "x", "createdAt": "2026-06-20T01:00:00Z", "reactions": [],
                             "anchor": {"type": "lines", "data": {"start": 3, "end": 7}}},
                            {"id": "c3", "channelId": "t", "senderType": "user", "senderId": "u1", "senderName": "A",
                             "content": "x", "createdAt": "2026-06-20T01:00:00Z", "reactions": [],
                             "anchor": {"type": "lines", "data": {"start": 4}}}
                          ]
                        }
                        """.trimIndent()
                )
            )

        val page = assertIs<ThreadApiResult.Success<ThreadAttachmentCommentsPage>>(api.attachmentComments("att-1")).data

        assertEquals(listOf("§ Intro", "L3–7", "L4"), page.comments.map { it.anchorLabel })
    }

    @Test
    fun attachmentCommentVideoTimestampAnchorParsesCanonicalPayload() = runBlocking {
        // Canonical wire shape: server attachmentCommentService normalizes
        // {type:"video-timestamp", data:{time}} (finite, >= 0, rounded to ms); web CommentAnchor.
        val api =
            RaftThreadApiClient(
                FakeThreadNetworkApi(
                    attachmentCommentsBody =
                        """
                        {
                          "threadChannelId": "thread-comments",
                          "viewer": {"canComment": true, "reason": "ok"},
                          "comments": [
                            {"id": "c1", "channelId": "t", "senderType": "user", "senderId": "u1", "senderName": "A",
                             "content": "x", "createdAt": "2026-06-20T01:00:00Z", "reactions": [],
                             "anchor": {"type": "video-timestamp", "data": {"time": 83.456}}},
                            {"id": "c2", "channelId": "t", "senderType": "user", "senderId": "u1", "senderName": "A",
                             "content": "x", "createdAt": "2026-06-20T01:00:00Z", "reactions": [],
                             "anchor": {"type": "video-timestamp", "data": {"time": 3725}}},
                            {"id": "c3", "channelId": "t", "senderType": "user", "senderId": "u1", "senderName": "A",
                             "content": "x", "createdAt": "2026-06-20T01:00:00Z", "reactions": [],
                             "anchor": {"type": "video-timestamp", "data": {"time": "12"}}},
                            {"id": "c4", "channelId": "t", "senderType": "user", "senderId": "u1", "senderName": "A",
                             "content": "x", "createdAt": "2026-06-20T01:00:00Z", "reactions": [],
                             "anchor": {"type": "lines", "data": {"start": 3, "end": 7}}},
                            {"id": "c5", "channelId": "t", "senderType": "user", "senderId": "u1", "senderName": "A",
                             "content": "x", "createdAt": "2026-06-20T01:00:00Z", "reactions": [], "anchor": null}
                          ]
                        }
                        """.trimIndent()
                )
            )

        val page = assertIs<ThreadApiResult.Success<ThreadAttachmentCommentsPage>>(api.attachmentComments("att-1")).data

        assertEquals(
            listOf(
                ThreadAttachmentCommentAnchor.VideoTimestamp(83.456),
                ThreadAttachmentCommentAnchor.VideoTimestamp(3725.0),
                null,
                null,
                null
            ),
            page.comments.map { it.anchor }
        )
        assertEquals(listOf("1:23.456", "1:02:05.000", null, "L3–7", null), page.comments.map { it.anchorLabel })
    }

    @Test
    fun attachmentCommentBodyCarriesVideoTimestampAnchorAndOmitsMissingOne() = runBlocking {
        assertEquals(
            """{"content":"cut here","anchor":{"type":"video-timestamp","data":{"time":83.456}}}""",
            buildSharedAttachmentCommentBody("cut here", ThreadAttachmentCommentAnchor.VideoTimestamp(83.456))
        )
        assertEquals("""{"content":"whole file"}""", buildSharedAttachmentCommentBody("whole file", null))

        val networkClient = RecordingThreadNetworkClient()
        val api = RaftThreadApiClient(NetworkRaftThreadApi(networkClient))
        assertIs<ThreadApiResult.Success<Unit>>(
            api.sendAttachmentComment("att-1", "cut here", ThreadAttachmentCommentAnchor.VideoTimestamp(12.0))
        )
        assertEquals(
            listOf(
                """POST attachments/att-1/comments priority=Foreground query= server= body={"content":"cut here","anchor":{"type":"video-timestamp","data":{"time":12.0}}}"""
            ),
            networkClient.calls
        )
    }

    @Test
    fun videoTimestampLabelMatchesWebAndServerFormat() {
        // server renderAnchorLabel: to the millisecond, M:SS.mmm / H:MM:SS.mmm.
        assertEquals("0:42.000", raftVideoTimestampLabel(42.0))
        assertEquals("1:22.500", raftVideoTimestampLabel(82.5))
        assertEquals("0:42.567", raftVideoTimestampLabel(42.567))
        assertEquals("1:00.000", raftVideoTimestampLabel(59.9996))
        assertEquals("1:01:01.250", raftVideoTimestampLabel(3661.25))
        assertEquals("0:00.000", raftVideoTimestampLabel(0.0))
        assertEquals("0:00.000", raftVideoTimestampLabel(-1.0))
        assertEquals("59:59.999", raftVideoTimestampLabel(3599.999))
        assertEquals("10:00:09.000", raftVideoTimestampLabel(36009.0))
    }

    @Test
    fun syncRequiresCanonicalRootArray() = runBlocking {
        val api = RaftThreadApiClient(FakeThreadNetworkApi(syncBody = """[{"id":"m2","content":"new","seq":2}]"""))

        val result = api.messageSync("channel-1", sinceSeq = 1)

        assertEquals(1, assertIs<ThreadApiResult.Success<ThreadMessagesPage>>(result).data.messageCount)
    }

    @Test
    fun channelMessagesPreserveTaskLifecycleSystemRows() = runBlocking {
        val api =
            RaftThreadApiClient(
                FakeThreadNetworkApi(
                    channelMessagesBody =
                        """
                        {
                          "messages": [
                            {
                              "id": "sys-done-1",
                              "channelId": "thread-1",
                              "senderType": "user",
                              "senderId": "system",
                              "senderName": "System",
                              "messageType": "system",
                              "content": "✅ artin moved #252 \"Implement Thread timeline system-message rendering\" to Done",
                              "createdAt": "2026-06-13T01:00:00Z",
                              "seq": 44
                            }
                          ],
                          "historyLimited": false
                        }
                        """.trimIndent()
                )
            )

        val result = api.channelMessages("thread-1")

        val message = assertIs<ThreadApiResult.Success<ThreadMessagesPage>>(result).data.messages.single()
        assertEquals("sys-done-1", message.id)
        assertEquals("system", message.messageType)
        assertEquals("✅ artin moved #252 \"Implement Thread timeline system-message rendering\" to Done", message.content)
    }

    @Test
    fun executePendingMentionActionsNormalizesLegacyInviteToCanonicalAdd() = runBlocking {
        val transport =
            FakeThreadNetworkApi(
                mentionActionBody = """{"results":[{"resolutionId":"res-1","status":"delivered","reason":null}]}"""
            )
        val api = RaftThreadApiClient(transport)

        val result = api.executePendingMentionActions("invite", listOf("res-1"))

        val row = assertIs<ThreadApiResult.Success<List<PendingMentionActionExecuteResult>>>(result).data.single()
        assertEquals("res-1", row.resolutionId)
        assertEquals("delivered", row.status)
        assertEquals("""{"action":"add","resolutionIds":["res-1"]}""", transport.lastMentionActionBody)
    }

    @Test
    fun executePendingMentionActionsPreservesHttpFailureForUserFacingClassification() = runBlocking {
        val rawError = """{"error":"must not be shown verbatim","code":"raw_permission_code"}"""
        val api =
            RaftThreadApiClient(
                FakeThreadNetworkApi(
                    mentionActionCode = 403,
                    mentionActionErrorBody = rawError
                )
            )

        val failure =
            assertIs<ThreadApiResult.Failure>(
                api.executePendingMentionActions("add", listOf("res-1"))
            )

        assertEquals(403, failure.code)
        assertEquals(rawError, failure.errorBodyText)
        assertEquals(null, failure.contractCode)
    }

    @Test
    fun executePendingMentionActionsMarksMalformedSuccessAsContractFailure() = runBlocking {
        val api = RaftThreadApiClient(FakeThreadNetworkApi(mentionActionBody = """{"results":"invalid"}"""))

        val failure =
            assertIs<ThreadApiResult.Failure>(
                api.executePendingMentionActions("add", listOf("res-1"))
            )

        assertEquals(200, failure.code)
        assertEquals("thread_mention_action_contract_mismatch", failure.contractCode)
    }

    @Test
    fun createThreadRequiresCanonicalThreadChannelId() = runBlocking {
        val api =
            RaftThreadApiClient(
                FakeThreadNetworkApi(createThreadBody = """{"threadChannelId":"thread-1","parentMessageId":"m1","created":true,"replyCount":2}""")
            )

        val result = api.createOrOpenThread("channel-1", "m1")

        val action = assertIs<ThreadApiResult.Success<ThreadActionResult>>(result).data
        assertEquals("thread-1", action.threadChannelId.value)
        assertEquals("m1", action.parentMessageId?.value)
        assertEquals(2, action.replyCount)
    }

    @Test
    fun networkThreadApiUsesRaftNetworkClientRoutesAndBodies() = runBlocking {
        val networkClient = RecordingThreadNetworkClient()
        val api = RaftThreadApiClient(NetworkRaftThreadApi(networkClient))

        assertIs<ThreadApiResult.Success<ThreadMessagesPage>>(api.channelMessages("thread-1", limit = 25, beforeSeq = 99))
        assertIs<ThreadApiResult.Success<ThreadMessagesPage>>(api.channelMessages("thread-1", limit = 25, afterSeq = 100))
        assertIs<ThreadApiResult.Success<ThreadMessagesPage>>(api.messageSync("channel-1", sinceSeq = 10, limit = 30))
        assertIs<ThreadApiResult.Success<ThreadMessagesPage>>(
            api.sendMessage("channel-1", "hello", asTask = true, attachmentIds = listOf("att-1"), randomId = "rid-1")
        )
        assertIs<ThreadApiResult.Success<ThreadAttachmentOpenTarget>>(api.attachmentUrl(DataRequestPriority.Visible, "att-1", disposition = "inline"))
        // A gallery neighbour's preload resolves its URL in the background lane.
        assertIs<ThreadApiResult.Success<ThreadAttachmentOpenTarget>>(api.attachmentUrl(DataRequestPriority.Background, "att-2", disposition = "inline"))
        assertIs<ThreadApiResult.Success<ThreadAttachmentCommentsPage>>(api.attachmentComments("att-1"))
        assertIs<ThreadApiResult.Success<Unit>>(api.sendAttachmentComment("att-1", "looks good"))
        assertIs<ThreadApiResult.Success<Unit>>(api.markChannelReadToSeq("channel-1", 42L))
        assertIs<ThreadApiResult.Success<Unit>>(api.markChannelReadAll("channel-1"))
        assertIs<ThreadApiResult.Success<Unit>>(api.saveMessage("msg-1"))
        assertIs<ThreadApiResult.Success<Unit>>(api.unsaveMessage("msg-1"))
        assertIs<ThreadApiResult.Success<MessageMutationSummary>>(api.addReaction("msg-1", "rocket"))
        assertIs<ThreadApiResult.Success<MessageMutationSummary>>(api.removeReaction("msg-1", "rocket"))
        assertIs<ThreadApiResult.Success<ThreadActionResult>>(api.createOrOpenThread("channel-1", "parent-1"))
        assertIs<ThreadApiResult.Success<List<PendingMentionActionExecuteResult>>>(
            api.executePendingMentionActions("notify", listOf("res-1"))
        )

        assertEquals(
            listOf(
                "GET messages/channel/thread-1 priority=Visible query=limit=25&before=99 server= body=",
                "GET messages/channel/thread-1 priority=Visible query=limit=25&after=100 server= body=",
                "GET messages/sync priority=Visible query=since_seq=10&limit=30&channel_id=channel-1 server= body=",
                """POST v2/messages priority=Foreground query= server= body={"channelId":"channel-1","content":"hello","attachmentIds":["att-1"],"asTask":true,"randomId":"rid-1"}""",
                "GET attachments/att-1/url priority=Visible query=disposition=inline server= body=",
                "GET attachments/att-2/url priority=Background query=disposition=inline server= body=",
                "GET attachments/att-1/comments priority=Visible query= server= body=",
                """POST attachments/att-1/comments priority=Foreground query= server= body={"content":"looks good"}""",
                """POST channels/channel-1/read priority=Foreground query= server= body={"seq":42}""",
                "POST channels/channel-1/read-all priority=Foreground query= server= body=",
                """POST channels/saved priority=Foreground query= server= body={"messageId":"msg-1"}""",
                "DELETE channels/saved/msg-1 priority=Foreground query= server= body=",
                """POST messages/msg-1/reactions priority=Foreground query= server= body={"emoji":"rocket"}""",
                """DELETE messages/msg-1/reactions priority=Foreground query= server= body={"emoji":"rocket"}""",
                """POST channels/channel-1/threads priority=Foreground query= server= body={"parentMessageId":"parent-1"}""",
                """POST messages/mention-actions/execute priority=Foreground query= server= body={"action":"notify","resolutionIds":["res-1"]}"""
            ),
            networkClient.calls
        )
    }

    @Test
    fun sendMessageBodyOmitsRandomIdWhenMissingOrBlank() {
        assertEquals(
            """{"channelId":"channel-1","content":"hello","attachmentIds":[],"asTask":false}""",
            buildSharedThreadSendMessageBody(channelId = "channel-1", body = "hello")
        )
        assertEquals(
            """{"channelId":"channel-1","content":"hello","attachmentIds":[],"asTask":false}""",
            buildSharedThreadSendMessageBody(channelId = "channel-1", body = "hello", randomId = " ")
        )
    }

    @Test
    fun sendMessageBodyCarriesStructuredMentionsInWebShape() {
        // Task #73: slock `routes/messages.ts` `parseStructuredMentions` reads `mentions[]` as
        // `{ type, id, name }`, the shape web `MessageInput.tsx` sends.
        val body =
            kotlinx.serialization.json.Json.parseToJsonElement(
                buildSharedThreadSendMessageBody(
                    ThreadSendMessageRequestBody(
                        channelId = "channel-1",
                        content = "hi @yezi",
                        randomId = "random-1",
                        mentions = listOf(ThreadSendMessageMention(type = "external", id = "projection-1", name = "yezi")),
                    )
                )
            ) as kotlinx.serialization.json.JsonObject
        val mention = (body["mentions"] as kotlinx.serialization.json.JsonArray).single() as kotlinx.serialization.json.JsonObject
        assertEquals(setOf("type", "id", "name"), mention.keys)
        assertEquals("\"external\"", mention["type"].toString())
        assertEquals("\"projection-1\"", mention["id"].toString())
        assertEquals("\"yezi\"", mention["name"].toString())
        assertEquals("\"random-1\"", body["randomId"].toString())
        // Without mentions the body is unchanged: no `mentions` key at all.
        val plain =
            kotlinx.serialization.json.Json.parseToJsonElement(
                buildSharedThreadSendMessageBody(ThreadSendMessageRequestBody(channelId = "channel-1", content = "hi"))
            ) as kotlinx.serialization.json.JsonObject
        assertFalse("mentions" in plain)
    }

    @Test
    fun sendMessageBodyWithMentionsOmitsAMissingOrBlankRandomId() {
        // Tenny (dm 429d8d43): slock `parseRandomId` rejects `"randomId": null` with a 400, so a send
        // with mentions and no randomId must leave the key out, as the plain send does.
        listOf(null, " ").forEach { randomId ->
            val body =
                kotlinx.serialization.json.Json.parseToJsonElement(
                    buildSharedThreadSendMessageBody(
                        ThreadSendMessageRequestBody(
                            channelId = "channel-1",
                            content = "hi @yezi",
                            randomId = randomId,
                            mentions = listOf(ThreadSendMessageMention(type = "external", id = "projection-1", name = "yezi")),
                        )
                    )
                ) as kotlinx.serialization.json.JsonObject
            assertFalse("randomId" in body, "randomId=$randomId body=$body")
            assertEquals(1, (body["mentions"] as kotlinx.serialization.json.JsonArray).size)
        }
    }

    @Test
    fun markChannelReadForwardsXRaftReadSeqHeader() = runBlocking {
        val fake =
            FakeThreadNetworkApi(
                readResponseHeaders = mapOf("X-Raft-Read-Seq" to listOf("77")),
            )
        val api = RaftThreadApiClient(fake)

        val toSeq = assertIs<ThreadApiResult.Success<Unit>>(api.markChannelReadToSeq("channel-1", 12L))
        assertEquals(77L, toSeq.readSeq)

        val readAll = assertIs<ThreadApiResult.Success<Unit>>(api.markChannelReadAll("channel-1"))
        assertEquals(77L, readAll.readSeq)

        val absentApi = RaftThreadApiClient(FakeThreadNetworkApi())
        val withoutHeader = assertIs<ThreadApiResult.Success<Unit>>(absentApi.markChannelReadAll("channel-1"))
        assertEquals(null, withoutHeader.readSeq)
    }

    private class FakeThreadNetworkApi(
        var channelMessagesBody: String = """{"messages":[],"historyLimited":false}""",
        var syncBody: String = "[]",
        var sendBody: String = """{"id":"m1","content":"sent","seq":1}""",
        var attachmentUrlBody: String = """{"url":"https://cdn.slock.ai/default"}""",
        var attachmentCommentsBody: String = """{"comments":[],"threadChannelId":"thread-comments"}""",
        var reactionBody: String = """{"id":"m1","reactions":[]}""",
        var createThreadBody: String = """{"threadChannelId":"thread-1"}""",
        var contextBody: String = """{"channelId":"c1","targetMessageId":"m1","messages":[],"historyLimited":false}""",
        var mentionActionBody: String = """{"results":[]}""",
        var mentionActionCode: Int = 200,
        var mentionActionErrorBody: String? = null,
        var readResponseHeaders: Map<String, List<String>> = emptyMap(),
    ) : SharedThreadNetworkApi {
        val unsavedMessageIds = mutableListOf<String>()
        var lastMentionActionBody: String? = null
        var lastReadToSeqRequest: Pair<String, Long>? = null
        override suspend fun channelMessages(
            threadId: String,
            limit: Int,
            beforeSeq: Long?,
            afterSeq: Long?
        ): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = channelMessagesBody)

        override suspend fun messageSync(channelId: String, sinceSeq: Long, limit: Int): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = syncBody)

        override suspend fun sendMessage(
            channelId: String,
            body: String,
            asTask: Boolean,
            attachmentIds: List<String>,
            randomId: String?
        ): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = sendBody)

        override suspend fun executePendingMentionActions(action: String, resolutionIds: List<String>): HomeNetworkResponse {
            lastMentionActionBody = buildPendingMentionActionExecuteBody(action, resolutionIds)
            return HomeNetworkResponse(
                code = mentionActionCode,
                bodyText = mentionActionBody.takeIf { mentionActionCode in 200..299 },
                errorBodyText = mentionActionErrorBody
            )
        }

        override suspend fun attachmentUrl(priority: DataRequestPriority, attachmentId: String, disposition: String?): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = attachmentUrlBody)

        override suspend fun attachmentHtmlPreviewUrl(attachmentId: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = attachmentUrlBody)

        override suspend fun attachmentComments(attachmentId: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = attachmentCommentsBody)

        override suspend fun sendAttachmentComment(attachmentId: String, body: String, anchor: build.raft.app.data.ThreadAttachmentCommentAnchor?): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")

        override suspend fun markChannelReadToSeq(channelId: String, seq: Long): HomeNetworkResponse {
            lastReadToSeqRequest = channelId to seq
            return HomeNetworkResponse(code = 200, bodyText = """{"ok":true,"seq":$seq}""", responseHeaders = readResponseHeaders)
        }

        override suspend fun markChannelReadAll(channelId: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""", responseHeaders = readResponseHeaders)

        override suspend fun saveMessage(messageId: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")

        override suspend fun unsaveMessage(messageId: String): HomeNetworkResponse {
            unsavedMessageIds += messageId
            return HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
        }

        override suspend fun addReaction(messageId: String, emoji: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = reactionBody)

        override suspend fun removeReaction(messageId: String, emoji: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = reactionBody)

        override suspend fun createOrOpenThread(channelId: String, parentMessageId: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = createThreadBody)

        override suspend fun messageContext(messageId: String, channelId: String?): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = contextBody)
    }

    // botiverse/slock ad70fdaa, packages/server/src/routes/attachmentStickers.api.test.ts
    @Test
    fun stickerRequestAndLegacyFallbackAreDistinct() = runTest {
        val network = RecordingThreadNetworkClient()
        val api = NetworkRaftThreadApi(network)
        val id = "0a1f5959-c35c-4a61-ad7e-97f1d764160d"
        api.sendSticker("channel", "[1 attachment]", id, "rid")
        val body = Json.parseToJsonElement(network.calls.single().substringAfter("body=")).jsonObject
        assertEquals("sticker", body.getValue("attachmentPresentations").jsonObject.getValue(id).jsonPrimitive.content)
        assertFalse("attachmentStickers" in body)
        val ref = StickerRef(packId = "raft.otters", version = 1, stickerId = "thumbs-up")
        api.sendSticker("channel", "先别发", id, "rid-v2", sticker = ref)
        val v2Body = Json.parseToJsonElement(network.calls.last().substringAfter("body=")).jsonObject
        assertEquals("先别发", v2Body.getValue("content").jsonPrimitive.content)
        assertEquals("sticker", v2Body.getValue("attachmentPresentations").jsonObject.getValue(id).jsonPrimitive.content)
        val wireRef = v2Body.getValue("attachmentStickers").jsonObject.getValue(id).jsonObject
        assertEquals("raft.otters", wireRef.getValue("packId").jsonPrimitive.content)
        assertEquals(1, wireRef.getValue("version").jsonPrimitive.content.toInt())
        assertEquals("thumbs-up", wireRef.getValue("stickerId").jsonPrimitive.content)
        api.sendMessage("channel", "[1 attachment]", false, listOf(id), "rid-2")
        assertFalse("attachmentPresentations" in network.calls.last())
        assertFalse("attachmentStickers" in network.calls.last())
        val limits = parseSharedAttachmentUploadCapabilities(
            """{"maxBytes":52428800,"stickers":{"maxBytes":262144,"maxEdgePx":512,"mimeTypes":["image/webp","image/png"]}}"""
        ).stickers
        assertEquals(512, limits?.maxEdgePx)
        assertEquals(262144L, limits?.maxBytes)
        assertEquals(null, limits?.packs)
        val v2Limits = parseSharedAttachmentUploadCapabilities(
            """{"maxBytes":52428800,"stickers":{"maxBytes":262144,"maxEdgePx":512,"mimeTypes":["image/webp","image/png"],"packs":[{"packId":"raft.otters","versions":[1]}]}}"""
        ).stickers
        assertEquals(true, v2Limits?.supportsSticker(ref))
        assertEquals(null, parseSharedAttachmentUploadCapabilities("""{"maxBytes":52428800}""").stickers)
    }

    @Test
    fun sendAndHistoryUseExplicitMarkerNotFilename() = runTest {
        val network = RecordingThreadNetworkClient()
        val api = RaftThreadApiClient(NetworkRaftThreadApi(network))
        val att = """{"id":"a","filename":"thumbs-up.webp","mimeType":"image/webp","sizeBytes":52412,"presentation":"sticker","sticker":{"packId":"raft.otters","version":1,"stickerId":"thumbs-up"}}"""
        val msg = """{"id":"m1","seq":1,"content":"先别发","attachments":[$att]}"""
        network.fixture = msg
        val ref = StickerRef("raft.otters", 1, "thumbs-up")
        val sent = assertIs<ThreadApiResult.Success<ThreadMessagesPage>>(api.sendSticker("channel","先别发","a","rid", sticker = ref))
        assertEquals("sticker", sent.data.messages.single().attachments.single().presentation)
        assertEquals(ref, sent.data.messages.single().attachments.single().sticker)
        network.fixture = """{"messages":[$msg],"historyLimited":false}"""
        val history = assertIs<ThreadApiResult.Success<ThreadMessagesPage>>(api.channelMessages("channel", limit = 10))
        val domainAtt = history.data.messages.single().attachments.single().toDomainAttachment()
        assertEquals("sticker", domainAtt.presentation)
        assertEquals(ref, domainAtt.sticker)
        val plain = Json.decodeFromString<WireAttachment>(
            """{"id":"a","filename":"raft-sticker-otter-v1-0.webp","mimeType":"image/webp"}"""
        )
        assertEquals(null, plain.toDomainAttachment().presentation)
        assertEquals(null, plain.toDomainAttachment().sticker)
    }

    private class RecordingThreadNetworkClient : RaftNetworkClient {
        var fixture: String? = null
        val calls = mutableListOf<String>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            fixture?.let { return ok(it) }
            val normalizedPath = path.trim('/')
            calls +=
                "$method $normalizedPath priority=$priority query=${query.joinToString("&") { "${it.first}=${it.second}" }} " +
                    "server=${serverIdOverride?.value.orEmpty()} body=${bodyText.orEmpty()}"
            return when {
                normalizedPath.startsWith("messages/channel/") -> ok(channelMessagesBody)
                normalizedPath == "messages/sync" -> ok(syncBody)
                normalizedPath == "v2/messages" && method == "POST" -> ok(sendBody)
                normalizedPath.startsWith("attachments/") && normalizedPath.endsWith("/comments") -> ok("""{"comments":[],"threadChannelId":"thread-comments"}""")
                normalizedPath == "messages/mention-actions/execute" && method == "POST" -> ok(mentionActionBody)
                normalizedPath.startsWith("attachments/") -> ok(attachmentUrlBody)
                normalizedPath.endsWith("/read") || normalizedPath.endsWith("/read-all") -> ok("""{"ok":true}""")
                normalizedPath == "channels/saved" && method == "POST" -> ok("""{"ok":true}""")
                normalizedPath.startsWith("channels/saved/") && method == "DELETE" -> ok("""{"ok":true}""")
                normalizedPath.endsWith("/reactions") -> ok(reactionBody)
                normalizedPath.endsWith("/threads") -> ok(createThreadBody)
                else -> HomeNetworkResponse(code = 404, bodyText = null, errorBodyText = "not found")
            }
        }

        override suspend fun uploadAttachments(
            priority: DataRequestPriority,
            channelId: ChannelId,
            files: List<MultipartFile>
        ): HomeNetworkResponse =
            HomeNetworkResponse(code = 501, bodyText = null)

        private fun ok(body: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = body)

        private companion object {
            const val channelMessagesBody =
                """{"messages":[{"id":"m1","content":"hello","seq":1}],"historyLimited":false}"""
            const val syncBody = """[{"id":"m2","content":"sync","seq":2}]"""
            const val sendBody = """{"id":"m3","content":"hello","seq":3}"""
            const val attachmentUrlBody = """{"url":"https://cdn.slock.ai/a.png","expiresAt":null}"""
            const val reactionBody = """{"id":"m1","reactions":[]}"""
            const val createThreadBody = """{"threadChannelId":"thread-1","parentMessageId":"parent-1","created":true}"""
            const val mentionActionBody = """{"results":[{"resolutionId":"res-1","status":"delivered"}]}"""
        }
    }
}
