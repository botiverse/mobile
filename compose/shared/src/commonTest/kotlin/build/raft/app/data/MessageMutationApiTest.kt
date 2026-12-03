package build.raft.app.data

import build.raft.app.model.ThreadId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #proj-mobile:#523: the edit & delete adapter against the server contract of botiverse/slock
 * #17863, merged to staging as 9b413f531a06c8b1f3d08db64e3c8e28beb9cd17 (final head
 * 522a566eb6ebe1668793806fab6e6f8fc19c710e; #17879 merged as 1f53e89c3b52; the route and service
 * are unchanged from d1e76fe3): `GET /api/messages/:id/edit`, `PATCH` and `DELETE
 * /api/messages/:id`, the `{code, error}` refusals, and `bodyRevision` sent as bigint text. The
 * payloads below follow `routes/messageMutations.ts`, `services/messageMutationService.ts` and
 * `routes/messageMutations.api.test.ts` at that head.
 */
class MessageMutationApiTest {
    @Test
    fun bodyRevisionIsReadAsTextOrNumberAndOnlyWhenPositive() {
        assertEquals(3L, parseMessageBodyRevision(JsonPrimitive("3")))
        assertEquals(3L, parseMessageBodyRevision(JsonPrimitive(3)))
        assertEquals(9_007_199_254_740_993L, parseMessageBodyRevision(JsonPrimitive("9007199254740993")))
        assertNull(parseMessageBodyRevision(JsonPrimitive("0")))
        assertNull(parseMessageBodyRevision(JsonPrimitive("x")))
        assertNull(parseMessageBodyRevision(null))
    }

    @Test
    fun savedEditCarriesRevisionAndEditedAtAndIgnoresReadBeforeCount() {
        val result =
            messageEditResultOf(
                200,
                """{"messageId":"m1","bodyRevision":"2","editedAt":"2026-12-02T08:00:30.000Z","readBefore":{"agents":3},"mutationWindowMs":120000}""",
                traceId = null,
            )
        assertEquals(MessageEditResult.Saved(bodyRevision = 2L, editedAt = "2026-12-02T08:00:30.000Z"), result)
    }

    @Test
    fun deleteAnswerIgnoresReadBeforeAndCarriesDeletedAtAndDeletedBy() {
        assertEquals(
            MessageDeleteResult.Deleted("2026-12-02T08:01:00.000Z", "author"),
            messageDeleteResultOf(200, """{"messageId":"m1","deletedAt":"2026-12-02T08:01:00.000Z","deletedBy":"author","mutationWindowMs":120000}""", null),
        )
        assertEquals(
            MessageDeleteResult.Deleted("2026-12-02T08:01:00.000Z", "author"),
            messageDeleteResultOf(200, """{"messageId":"m1","deletedAt":"2026-12-02T08:01:00.000Z","deletedBy":"author","readBefore":{"agents":4}}""", null),
        )
    }

    @Test
    fun everyRefusalCodeOfTheContractMapsToItsCase() {
        fun refusal(code: Int, errorCode: String, extra: String = "", retryAfter: String? = null) =
            messageMutationRefusalOf(code, """{"code":"$errorCode","error":"x"$extra}""", traceId = "t1", retryAfterHeader = retryAfter)

        assertEquals(MessageMutationRefusal.WindowExpired, refusal(409, "message_mutation_window_expired"))
        assertEquals(MessageMutationRefusal.EditLimitReached, refusal(409, "edit_limit_reached"))
        assertEquals(MessageMutationRefusal.AlreadyDeleted, refusal(409, "message_deleted"))
        assertEquals(MessageMutationRefusal.ChannelReadOnly, refusal(403, "channel_read_only"))
        assertEquals(MessageMutationRefusal.NotFound, refusal(404, "message_not_found"))
        assertEquals(MessageMutationRefusal.EditUnavailable, refusal(409, "edit_unavailable"))
        assertEquals(MessageMutationRefusal.RateLimited(60), refusal(429, "rate_limited", retryAfter = "60"))
        assertEquals(MessageMutationRefusal.RateLimited(12), refusal(429, "rate_limited", retryAfter = "12"))
        assertEquals(
            MessageMutationRefusal.RevisionConflict(currentRevision = 2L, currentContent = "winner"),
            refusal(409, "message_revision_conflict", extra = ""","bodyRevision":"2","content":"winner""""),
        )
        // A conflict without the current version can't offer "see current": a plain failure.
        assertIs<MessageMutationRefusal.Failed>(refusal(409, "message_revision_conflict"))
        // The codes with no case of their own, and one this build doesn't know: the server's own
        // sentence and the trace ID reach the toast (bodies as messageMutationService.ts writes them).
        for ((status, code, text) in listOf(
            Triple(403, "assistant_mutation_forbidden", "Only the owner can edit or delete messages in the app."),
            Triple(400, "invalid_request", "Provide text, a positive revision and a request ID."),
            Triple(409, "idempotency_conflict", "Request ID already used."),
            Triple(409, "some_future_code", "Something new."),
        )) {
            val failed = assertIs<MessageMutationRefusal.Failed>(
                messageMutationRefusalOf(status, """{"code":"$code","error":"$text"}""", traceId = "t1"),
            )
            assertEquals(code, failed.error.code)
            assertEquals(text, failed.error.serverMessage)
            assertEquals("t1", failed.error.traceId)
        }
        // Unreadable bodies: the status decides.
        assertEquals(MessageMutationRefusal.RateLimited(60), messageMutationRefusalOf(429, null, null))
        assertEquals(MessageMutationRefusal.NotFound, messageMutationRefusalOf(404, "<html>", null))
        assertIs<MessageMutationRefusal.Failed>(messageMutationRefusalOf(500, null, null))
    }

    @Test
    fun retryAfterFallsBackToTheServersMinute() {
        assertEquals(60, parseRetryAfterSeconds(null))
        assertEquals(60, parseRetryAfterSeconds("soon"))
        assertEquals(60, parseRetryAfterSeconds("0"))
        assertEquals(5, parseRetryAfterSeconds(" 5 "))
    }

    @Test
    fun editSourceNeedsTheTextAndTheVersion() {
        // beginMessageEdit: `{ content, bodyRevision: row.revision (text), mutableUntil }`.
        val ready =
            messageEditSourceResultOf(
                200,
                """{"content":"initial","bodyRevision":"1","mutableUntil":"2026-12-02T08:02:00.000Z"}""",
                null,
            )
        assertEquals(
            MessageEditSourceResult.Ready(MessageEditSource("initial", 1L, mutableUntil = "2026-12-02T08:02:00.000Z")),
            ready,
        )
        val noVersion = messageEditSourceResultOf(200, """{"content":"initial","mutableUntil":"2026-12-02T08:02:00.000Z"}""", "t2")
        val unreadable = assertIs<MessageMutationRefusal.Failed>(assertIs<MessageEditSourceResult.Refused>(noVersion).refusal)
        assertEquals("t2", unreadable.error.traceId)
        assertEquals(
            MessageEditSourceResult.Refused(MessageMutationRefusal.EditUnavailable),
            messageEditSourceResultOf(409, """{"code":"edit_unavailable","error":"This message is unavailable for editing."}""", "t3"),
        )
    }

    @Test
    fun aListRowCarriesTheWindowAndEditFieldsButNoVersion() {
        // enrichWithSenderNames at #17863: editedAt / deletedBy / mutableUntil on every row, no bodyRevision.
        val row =
            parseSharedChannelMessages(
                """
                {"messages":[{"id":"m1","seq":7,"channelId":"c1","senderType":"user","senderId":"u1","senderName":"Ada",
                  "messageType":"chat","content":"edited","createdAt":"2026-12-02T08:00:00.000Z",
                  "editedAt":"2026-12-02T08:00:30.000Z","deletedBy":null,"mutableUntil":"2026-12-02T08:02:00.000Z"}]}
                """.trimIndent(),
                fallbackThreadId = ThreadId("c1"),
            ).messages.single()
        assertEquals("2026-12-02T08:00:30.000Z", row.editedAt)
        assertEquals("2026-12-02T08:02:00.000Z", row.mutableUntil)
        assertNull(row.deletedBy)
        assertNull(row.bodyRevision)
    }

    @Test
    fun editRequestSendsTheExpectedRevisionAsText() {
        val body = Json.parseToJsonElement(messageEditRequestBody("new text", 7L, "req-1")).jsonObject
        assertEquals("new text", body["content"]?.jsonPrimitive?.content)
        assertEquals(JsonPrimitive("7"), body["expectedRevision"])
        assertEquals("req-1", body["requestId"]?.jsonPrimitive?.content)
    }

    @Test
    fun hideDecodesServerPayloadAndHiddenForMeFlag() {
        assertTrue(MESSAGE_HIDE_FOR_ME_ROUTE_READY)
        assertEquals(
            MessageHideResult.Done(messageId = "m1", channelId = "c1", hiddenForMe = false),
            messageHideResultOf(200, """{"messageId":"m1","channelId":"c1","hidden":true}""", null),
        )
        assertEquals(
            MessageHideResult.Done(messageId = "m1", channelId = "c1", hiddenForMe = true),
            messageHideResultOf(200, """{"messageId":"m1","channelId":"c1","hidden":true,"hiddenForMe":true}""", null),
        )
        val unreadable = assertIs<MessageHideResult.Refused>(messageHideResultOf(200, null, "t-unreadable"))
        val failed = assertIs<MessageMutationRefusal.Failed>(unreadable.refusal)
        assertEquals("message_hide_unreadable", failed.error.code)
        assertEquals("t-unreadable", failed.error.traceId)
        assertIs<MessageHideResult.Refused>(messageHideResultOf(200, """{"messageId":"m1","channelId":"c1","hidden":false}""", "t-false"))
        assertEquals(
            MessageHideResult.Refused(MessageMutationRefusal.NotFound),
            messageHideResultOf(404, """{"code":"message_not_found","error":"Not found"}""", "t-404"),
        )
    }

    @Test
    fun listRowDecodesHiddenForMePlaceholderWithoutSenderFields() {
        val parsed =
            parseSharedChannelMessages(
                """
                {"messages":[
                  {"id":"m-root","seq":10,"channelId":"c1","threadId":null,"content":"","createdAt":"2026-12-02T08:00:00.000Z","hiddenForMe":true,"replyCount":2},
                  {"id":"m-bad","seq":11,"channelId":"c1","content":"missing sender","createdAt":"2026-12-02T08:00:05.000Z"}
                ]}
                """.trimIndent(),
                fallbackThreadId = ThreadId("c1"),
            )
        val placeholder = parsed.messages.single()
        assertEquals("m-root", placeholder.id.value)
        assertTrue(placeholder.hiddenForMe)
        assertEquals("", placeholder.body)
        assertEquals(2, placeholder.replyCount)
    }

    @Test
    fun inboxSnapshotDecodesLatestHiddenForMeAndParentHiddenForMe() {
        val snapshot =
            parseSharedInboxSnapshot(
                """
                {
                  "items": [
                    {
                      "kind": "channel",
                      "channelId": "c1",
                      "channelName": "general",
                      "channelType": "channel",
                      "unreadCount": 0,
                      "lastMessageId": "m9",
                      "latestActivitySeq": "9",
                      "lastMessagePreview": "",
                      "latestHiddenForMe": true,
                      "lastMessageAt": "2026-12-02T08:05:00.000Z"
                    },
                    {
                      "kind": "thread",
                      "threadChannelId": "t1",
                      "parentMessageId": "m-root",
                      "parentChannelId": "c1",
                      "parentChannelName": "general",
                      "parentChannelType": "channel",
                      "parentMessagePreview": "",
                      "hiddenForMe": true,
                      "latestActivityMessageId": "m-reply",
                      "latestActivityPreview": "",
                      "latestHiddenForMe": true,
                      "unreadCount": 0,
                      "replyCount": 1,
                      "lastActivityAt": "2026-12-02T08:06:00.000Z"
                    }
                  ],
                  "totalUnreadCount": 0
                }
                """.trimIndent(),
            )
        val items = snapshot?.items ?: error("expected snapshot")
        assertEquals(2, items.size)
        val channelRow = items[0]
        assertTrue(channelRow.latestHiddenForMe)
        assertFalse(channelRow.hiddenForMe)
        val threadRow = items[1]
        assertTrue(threadRow.hiddenForMe)
        assertTrue(threadRow.latestHiddenForMe)
    }
}
