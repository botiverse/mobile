package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(RaftCoreInternalApi::class)
class ThreadRepliesAuthorityMergeConformanceTest {

    private val page =
        ThreadRepliesPageIdentity(
            serverId = "srv-1",
            principalId = "usr-1",
            parentScopeKind = "channel",
            parentScopeId = "ch-1",
        )

    private val identity =
        ThreadRepliesScopeIdentity(
            page = page,
            parentMessageId = "parent-1",
            threadChannelId = "thread-1",
        )

    private fun resourceBytes(path: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream(path)) { "missing test resource $path" }.readBytes()

    private fun parseReply(element: JsonElement): ReplyPreview =
        when (element) {
            is JsonPrimitive -> {
                val seq = element.long
                ReplyPreview(
                    messageId = "m-$seq",
                    seq = seq,
                    content = "r-$seq",
                    senderId = "u-$seq",
                    senderType = "human",
                    senderName = "user-$seq",
                    senderAvatarUrl = null,
                    createdAt = "2026-12-16T10:00:00Z",
                )
            }
            is JsonObject -> {
                val seq = element.getValue("seq").jsonPrimitive.long
                val messageId = element["messageId"]?.jsonPrimitive?.content ?: "m-$seq"
                ReplyPreview(
                    messageId = messageId,
                    seq = seq,
                    content = element["content"]?.jsonPrimitive?.content ?: "r-$seq",
                    senderId = element["senderId"]?.jsonPrimitive?.content ?: "u-$seq",
                    senderType = element["senderType"]?.jsonPrimitive?.content ?: "human",
                    senderName = element["senderName"]?.jsonPrimitive?.content ?: "user-$seq",
                    senderAvatarUrl = null,
                    createdAt = element["createdAt"]?.jsonPrimitive?.content ?: "2026-12-16T10:00:00Z",
                    updatedAt = element["updatedAt"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                    truncated = element["truncated"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.booleanOrNull,
                    attachmentCount = element["attachmentCount"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.intOrNull,
                )
            }
            else -> error("Unsupported reply vector element: $element")
        }

    private fun parseAuthority(raw: String): ThreadReplyProjectionAuthority =
        when (raw) {
            "LocalChildSynthesized" -> ThreadReplyProjectionAuthority.LocalChildSynthesized
            "LocalCache" -> ThreadReplyProjectionAuthority.LocalCache
            "Authoritative" -> ThreadReplyProjectionAuthority.Authoritative
            else -> error("Unknown authority in vector: $raw")
        }

    @Test
    fun authorityMergeRulesMatchBehaviorVectorsStepByStep() {
        val vector =
            Json.parseToJsonElement(
                resourceBytes("/sync/threadRepliesAuthorityMerge.vectors.json").decodeToString(),
            ).jsonObject
        val cap = vector.getValue("cap").jsonPrimitive.int
        val cases = vector.getValue("cases").jsonArray
        assertTrue(cases.size >= 18, "expected full authority-merge vector suite")

        for (caseElement in cases) {
            val caseObj = caseElement.jsonObject
            val name = caseObj.getValue("name").jsonPrimitive.content
            var current: ThreadReplyScopeProjection? = null

            for ((stepIndex, stepElement) in caseObj.getValue("steps").jsonArray.withIndex()) {
                val step = stepElement.jsonObject
                val before = current
                current =
                    when (val op = step.getValue("op").jsonPrimitive.content) {
                        "merge" -> {
                            val authority = parseAuthority(step.getValue("authority").jsonPrimitive.content)
                            val replies = step.getValue("replies").jsonArray.map(::parseReply)
                            val replyCount = step.getValue("replyCount").jsonPrimitive.int
                            val rebaseline = step["rebaseline"]?.jsonPrimitive?.booleanOrNull ?: false
                            val confirmed =
                                if (step.containsKey("authoritativeConfirmedReplyCount")) {
                                    step["authoritativeConfirmedReplyCount"]
                                        ?.takeUnless { it is JsonNull }
                                        ?.jsonPrimitive
                                        ?.intOrNull
                                } else if (authority == ThreadReplyProjectionAuthority.Authoritative) {
                                    replyCount
                                } else {
                                    null
                                }
                            val incoming =
                                ThreadReplyScopeProjection(
                                    identity = identity,
                                    model = initialThreadRepliesReadModel(replies, replyCount, cap),
                                    authority = authority,
                                    authoritativeConfirmedReplyCount = confirmed,
                                    revision = 1L,
                                )
                            mergeThreadReplyProjection(
                                held = before,
                                incoming = incoming,
                                rebaseline = rebaseline,
                                limit = cap,
                            )
                        }
                        "live_frame" -> {
                            val seq = step.getValue("seq").jsonPrimitive.long
                            val messageId = step["messageId"]?.jsonPrimitive?.content ?: "m-$seq"
                            val reply =
                                ReplyPreview(
                                    messageId = messageId,
                                    seq = seq,
                                    content = step["content"]?.jsonPrimitive?.content ?: "r-$seq",
                                    senderId = "u-$seq",
                                    senderType = step["senderType"]?.jsonPrimitive?.content ?: "human",
                                    senderName = "user-$seq",
                                    senderAvatarUrl = null,
                                    createdAt = step["createdAt"]?.jsonPrimitive?.content ?: "2026-12-16T10:00:00Z",
                                )
                            applyLiveReplyFrameToProjection(
                                held = before,
                                identity = identity,
                                reply = reply,
                                frameReplyCount = step.getValue("replyCount").jsonPrimitive.int,
                                limit = cap,
                            )
                        }
                        "live_edit" -> {
                            applyLiveReplyEditToProjection(
                                held = before,
                                messageId = step.getValue("messageId").jsonPrimitive.content,
                                seq = step.getValue("seq").jsonPrimitive.long,
                                content = step.getValue("content").jsonPrimitive.content,
                                updatedAt = step.getValue("updatedAt").jsonPrimitive.content,
                                attachmentCount = step["attachmentCount"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.intOrNull,
                            )
                        }
                        else -> error("$name step $stepIndex: unknown op $op")
                    }

                step["expectUnchanged"]?.jsonPrimitive?.booleanOrNull?.let { expectUnchanged ->
                    if (expectUnchanged) {
                        assertSame(
                            before,
                            current,
                            "$name step $stepIndex: expected reference-stable no-op",
                        )
                    } else {
                        assertNotSame(
                            before,
                            current,
                            "$name step $stepIndex: expected updated projection instance",
                        )
                    }
                }
            }

            val finalProjection = assertNotNull(current, "$name: final projection must be non-null")
            val expect = caseObj.getValue("expect").jsonObject
            assertEquals(
                parseAuthority(expect.getValue("authority").jsonPrimitive.content),
                finalProjection.authority,
                "$name: authority diverged",
            )
            assertEquals(
                expect.getValue("replies").jsonArray.map { it.jsonPrimitive.long },
                finalProjection.model.replies.map { it.seq },
                "$name: replies (by seq) diverged",
            )
            assertEquals(
                expect.getValue("replyCount").jsonPrimitive.int,
                finalProjection.model.replyCount,
                "$name: replyCount diverged",
            )
            assertEquals(
                expect.getValue("snapshotSeq").jsonPrimitive.long,
                finalProjection.model.snapshotSeq,
                "$name: snapshotSeq diverged",
            )
            val expectedConfirmed =
                expect["authoritativeConfirmedReplyCount"]
                    ?.takeUnless { it is JsonNull }
                    ?.jsonPrimitive
                    ?.intOrNull
            assertEquals(
                expectedConfirmed,
                finalProjection.authoritativeConfirmedReplyCount,
                "$name: authoritativeConfirmedReplyCount diverged",
            )

            expect["replyContents"]?.jsonObject?.forEach { (messageId, expectedContent) ->
                val actual = finalProjection.model.replies.firstOrNull { it.messageId == messageId }
                assertNotNull(actual, "$name: missing reply $messageId")
                assertEquals(
                    expectedContent.jsonPrimitive.content,
                    actual.content,
                    "$name: content for $messageId diverged",
                )
            }
            expect["replyAttachmentCounts"]?.jsonObject?.forEach { (messageId, expectedCount) ->
                val actual = finalProjection.model.replies.firstOrNull { it.messageId == messageId }
                assertNotNull(actual, "$name: missing reply $messageId")
                assertEquals(
                    expectedCount.jsonPrimitive.intOrNull,
                    actual.attachmentCount,
                    "$name: attachmentCount for $messageId diverged",
                )
            }

            caseObj["hydrationChecks"]?.jsonArray?.forEachIndexed { checkIndex, checkElement ->
                val check = checkElement.jsonObject
                val expectation =
                    ThreadReplyHydrationExpectation(
                        parentMessageId = identity.parentMessageId,
                        expectedReplyCount = check.getValue("expectedReplyCount").jsonPrimitive.int,
                        unreadReplyCount = check["unreadReplyCount"]?.jsonPrimitive?.intOrNull ?: 0,
                        isUnreadJumpTarget = check["isUnreadJumpTarget"]?.jsonPrimitive?.booleanOrNull ?: false,
                    )
                val planned =
                    planMissingReplyHydration(
                        parents = listOf(expectation),
                        projections = mapOf(identity.parentMessageId to finalProjection),
                        limit = cap,
                    )
                val expectPlanned = check.getValue("expectPlanned").jsonPrimitive.boolean
                assertEquals(
                    if (expectPlanned) listOf(identity.parentMessageId) else emptyList(),
                    planned,
                    "$name hydrationCheck[$checkIndex] diverged",
                )
            }
        }
    }
}
