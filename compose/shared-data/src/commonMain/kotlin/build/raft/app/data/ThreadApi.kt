package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.MessageType
import build.raft.app.parsedMessageTypeOrNull
import build.raft.app.raftLogInfo
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.network.RaftFailedRequestTraceIds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.TimeSource

private val threadApiJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
}

/**
 * Typed Thread/Message boundary.
 *
 * Server contracts:
 *  - `packages/server/src/routes/messages.ts`:
 *      GET messages → `{ messages, historyLimited }` (no `hasMore`/`hasNextPage`)
 *      GET messages/sync → root array
 *      POST v2/messages ([SendMessagePath]) → `{ message, pendingMentionActions?,
 *        unresolvedMentionHandles?, deliveryWarnings? }` (`messageV2Router`, web
 *        `messageStore.sendMessage`). A bare created message (the v1 `POST messages` shape) is
 *        still accepted.
 *  - `packages/server/src/routes/files.ts`: `{ url, expiresAt? }`.
 *  - `packages/server/src/routes/threads.ts`: `{ threadChannelId,
 *    parentMessageId?, created? }`.
 *
 * Field names are exact camelCase. No snake_case fallbacks, no
 * `hasMore`/`hasNextPage`/`downloadUrl` speculation.
 */
@RaftCoreInternalApi interface RaftThreadApi {
    suspend fun channelMessages(
        threadId: String,
        limit: Int = 50,
        beforeSeq: Long? = null,
        afterSeq: Long? = null
    ): ThreadApiResult<ThreadMessagesPage>
    suspend fun messageSync(channelId: String, sinceSeq: Long, limit: Int = 50): ThreadApiResult<ThreadMessagesPage>

    /**
     * Task #168 step 1: the gap catch-up's latest page — the same `messages/channel/{id}?limit=` request
     * as an uncursored [channelMessages], named separately so the catch-up is its own call site.
     */
    suspend fun gapCatchUpChannelMessages(threadId: String, limit: Int): ThreadApiResult<ThreadMessagesPage> =
        channelMessages(threadId = threadId, limit = limit)
    suspend fun messageContext(messageId: String, channelId: String? = null): ThreadApiResult<SharedMessagesPayload>
    suspend fun sendSticker(
        channelId: String,
        body: String,
        id: String,
        randomId: String,
        sticker: StickerRef? = null,
    ): ThreadApiResult<ThreadMessagesPage> =
        sendMessage(channelId, body, false, listOf(id), randomId)

    suspend fun sendMessage(
        channelId: String,
        body: String,
        asTask: Boolean = false,
        attachmentIds: List<String> = emptyList(),
        randomId: String? = null
    ): ThreadApiResult<ThreadMessagesPage>

    /**
     * [sendMessage] carrying structured `mentions` (Slack-bridge `external` picks). Only the network
     * implementation sends them; a fake without an override sends the plain message.
     */
    suspend fun sendMessageWithMentions(
        channelId: String,
        body: String,
        asTask: Boolean,
        attachmentIds: List<String>,
        randomId: String?,
        mentions: List<ThreadSendMessageMention>,
    ): ThreadApiResult<ThreadMessagesPage> =
        sendMessage(channelId = channelId, body = body, asTask = asTask, attachmentIds = attachmentIds, randomId = randomId)
    suspend fun executePendingMentionActions(
        action: String,
        resolutionIds: List<String>
    ): ThreadApiResult<List<PendingMentionActionExecuteResult>>
    suspend fun attachmentUrl(
        priority: DataRequestPriority,
        attachmentId: String,
        disposition: String? = null
    ): ThreadApiResult<ThreadAttachmentOpenTarget>
    /**
     * Single attachment URL with an optional `variant` (`"playback"` for video playback renditions,
     * #raft-architecture:#85 §4.5). Fakes overriding only the 3-arg overload inherit it cleanly.
     */
    suspend fun attachmentUrl(
        priority: DataRequestPriority,
        attachmentId: String,
        disposition: String?,
        variant: String?,
    ): ThreadApiResult<ThreadAttachmentOpenTarget> =
        attachmentUrl(priority, attachmentId, disposition)
    /**
     * Batch inline URL resolution (`POST /api/attachments/urls`, #proj-mobile:#293). Fakes that
     * only override [attachmentUrl] fall back to per-id calls automatically.
     */
    suspend fun attachmentUrls(
        priority: DataRequestPriority,
        attachmentIds: List<String>,
    ): ThreadApiResult<Map<String, ThreadAttachmentOpenTarget>> =
        attachmentUrls(priority, attachmentIds, variant = null)
    suspend fun attachmentUrls(
        priority: DataRequestPriority,
        attachmentIds: List<String>,
        variant: String?,
    ): ThreadApiResult<Map<String, ThreadAttachmentOpenTarget>> {
        val resolved = LinkedHashMap<String, ThreadAttachmentOpenTarget>()
        var lastFailure: ThreadApiResult.Failure? = null
        for (rawId in attachmentIds) {
            val id = rawId.trim()
            if (id.isEmpty() || resolved.containsKey(id)) continue
            val single =
                if (variant != null) {
                    attachmentUrl(priority, id, disposition = "inline", variant = variant)
                } else {
                    attachmentUrl(priority, id, disposition = "inline")
                }
            when (single) {
                is ThreadApiResult.Success -> resolved[id] = single.data
                is ThreadApiResult.Failure -> lastFailure = single
            }
        }
        return if (resolved.isNotEmpty() || lastFailure == null) {
            ThreadApiResult.Success(resolved)
        } else {
            lastFailure
        }
    }
    suspend fun attachmentHtmlPreviewUrl(attachmentId: String): ThreadApiResult<ThreadAttachmentOpenTarget>
    suspend fun attachmentComments(attachmentId: String): ThreadApiResult<ThreadAttachmentCommentsPage>
    suspend fun sendAttachmentComment(
        attachmentId: String,
        body: String,
        anchor: ThreadAttachmentCommentAnchor? = null
    ): ThreadApiResult<Unit>

    /**
     * [sendAttachmentComment] with the comment's images (`attachmentIds`, slock#19510). A fake
     * without an override sends the words alone when there are no images.
     */
    suspend fun sendAttachmentCommentWithImages(
        attachmentId: String,
        body: String,
        anchor: ThreadAttachmentCommentAnchor?,
        attachmentIds: List<String>,
    ): ThreadApiResult<Unit> =
        if (attachmentIds.isEmpty()) sendAttachmentComment(attachmentId, body, anchor) else ThreadApiResult.Failure(code = 404)

    /** `GET /attachments/:id/comment-drafts` (slock#19516): the viewer's own drafts, in send order. Fakes answer 404 (no drafts). */
    suspend fun attachmentCommentDrafts(attachmentId: String): ThreadApiResult<List<ThreadAttachmentCommentDraft>> =
        ThreadApiResult.Failure(code = 404)

    /** `POST /attachments/:id/comment-drafts` (a new draft) or `PUT …/:draftId` (its words anew). */
    suspend fun saveAttachmentCommentDraft(
        attachmentId: String,
        draftId: String?,
        input: ThreadAttachmentCommentDraftInput,
    ): ThreadApiResult<ThreadAttachmentCommentDraft> = ThreadApiResult.Failure(code = 404)

    /** `DELETE /attachments/:id/comment-drafts/:draftId` (204; 404 `draft_not_found` when it went). */
    suspend fun deleteAttachmentCommentDraft(attachmentId: String, draftId: String): ThreadApiResult<Unit> =
        ThreadApiResult.Failure(code = 404)

    /** `POST /attachments/:id/comment-drafts/send` `{draftIds}`: one batch; 200 even when it stopped partway. */
    suspend fun sendAttachmentCommentDrafts(
        attachmentId: String,
        draftIds: List<String>,
    ): ThreadApiResult<ThreadAttachmentCommentDraftSendResult> = ThreadApiResult.Failure(code = 404)
    suspend fun markChannelReadToSeq(channelId: String, seq: Long): ThreadApiResult<Unit>
    suspend fun markChannelReadAll(channelId: String): ThreadApiResult<Unit>
    suspend fun saveMessage(messageId: String): ThreadApiResult<Unit>
    suspend fun unsaveMessage(messageId: String): ThreadApiResult<Unit>
    suspend fun addReaction(messageId: String, emoji: String): ThreadApiResult<MessageMutationSummary>
    suspend fun removeReaction(messageId: String, emoji: String): ThreadApiResult<MessageMutationSummary>
    suspend fun createOrOpenThread(channelId: String, parentMessageId: String): ThreadApiResult<ThreadActionResult>
}

@RaftCoreInternalApi class RaftThreadApiClient(
    private val transport: SharedThreadNetworkApi,
    private val diagnosticsLogger: (String) -> Unit = {},
    // Response bodies are decoded off the caller's dispatcher. Injectable so a virtual-time test
    // (kotlinx-coroutines-test) keeps the decode on its scheduler instead of a real thread pool
    // the scheduler cannot see (task #41).
    private val parseDispatcher: CoroutineDispatcher = RaftJsonParseDispatcher,
) : RaftThreadApi {
    override suspend fun channelMessages(
        threadId: String,
        limit: Int,
        beforeSeq: Long?,
        afterSeq: Long?
    ): ThreadApiResult<ThreadMessagesPage> =
        transport.channelMessages(threadId = threadId, limit = limit, beforeSeq = beforeSeq, afterSeq = afterSeq)
            // An `after` page never computes `historyLimited` (the server answers false): it says
            // nothing about the window's start.
            .toChannelMessagesPage(hiddenHistoryChannelId = threadId.takeIf { afterSeq == null })

    override suspend fun gapCatchUpChannelMessages(threadId: String, limit: Int): ThreadApiResult<ThreadMessagesPage> =
        transport.gapCatchUpChannelMessages(threadId = threadId, limit = limit)
            .toChannelMessagesPage(hiddenHistoryChannelId = threadId)

    /** [hiddenHistoryChannelId]: record the page's history window there ([RaftHiddenHistoryStore]). */
    private suspend fun HomeNetworkResponse.toChannelMessagesPage(hiddenHistoryChannelId: String?): ThreadApiResult<ThreadMessagesPage> =
        mapThreadBody(
                contractCode = "thread_messages_contract_mismatch",
                serializer = ChannelMessagesResponseDto.serializer(),
                diagnosticsLogger = diagnosticsLogger,
                parseDispatcher = parseDispatcher
            ) { wire ->
                hiddenHistoryChannelId?.let { channelId ->
                    RaftHiddenHistoryStore.record(channelId, wire.historyLimited == true, parseHiddenHistory(wire.hiddenHistory))
                }
                ThreadMessagesPage(
                    messages = wire.messages,
                    canLoadMoreBefore = wire.historyLimited,
                    canLoadMoreAfter = null,
                    channelArchived = wire.channelArchived,
                )
            }

    override suspend fun messageSync(channelId: String, sinceSeq: Long, limit: Int): ThreadApiResult<ThreadMessagesPage> =
        transport.messageSync(channelId = channelId, sinceSeq = sinceSeq, limit = limit)
            .mapThreadBody(
                contractCode = "thread_sync_contract_mismatch",
                serializer = ListSerializer(WireMessage.serializer()),
                diagnosticsLogger = diagnosticsLogger,
                parseDispatcher = parseDispatcher
            ) { wire ->
                ThreadMessagesPage(
                    messages = wire,
                    canLoadMoreBefore = null,
                    canLoadMoreAfter = false,
                )
            }

    override suspend fun messageContext(
        messageId: String,
        channelId: String?
    ): ThreadApiResult<SharedMessagesPayload> {
        val response = transport.messageContext(messageId = messageId, channelId = channelId)
        if (!response.isSuccessful) {
            return ThreadApiResult.Failure(
                code = response.code,
                // The refusal's body: a 404 `history_limited` names the hidden target
                // (MessageContextHistoryLimitedApi.kt, RaftQuotedPermalinkHistoryLimitedMemo.kt).
                errorBodyText = response.bodyText?.takeIf { it.isNotBlank() } ?: response.errorBodyText,
                contractCode = "message_context_contract_mismatch",
                traceId = response.traceId,
                retryAfterMillis = if (response.code == 429) response.raftRetryAfterMillis() else null,
            )
        }
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return ThreadApiResult.Failure(
                    code = response.code,
                    contractCode = "message_context_contract_mismatch",
                    traceId = response.traceId
                )
        val payload =
            parseSharedMessageContext(
                bodyText = body,
                fallbackThreadId = ThreadId(channelId?.takeIf { it.isNotBlank() } ?: messageId),
                diagnostics = diagnosticsLogger
            )
        if (payload.messages.isEmpty()) {
            return ThreadApiResult.Failure(
                code = response.code,
                contractCode = "message_context_contract_mismatch",
                traceId = response.traceId
            )
        }
        return ThreadApiResult.Success(payload)
    }

    override suspend fun sendSticker(
        channelId: String,
        body: String,
        id: String,
        randomId: String,
        sticker: StickerRef?,
    ) =
        transport.sendSticker(channelId, body, id, randomId, sticker).mapThreadSendBody(
            contractCode = "thread_send_contract_mismatch",
            diagnosticsLogger = diagnosticsLogger,
            parseDispatcher = parseDispatcher
        )

    override suspend fun sendMessage(
        channelId: String,
        body: String,
        asTask: Boolean,
        attachmentIds: List<String>,
        randomId: String?
    ): ThreadApiResult<ThreadMessagesPage> =
        transport.sendMessage(
            channelId = channelId,
            body = body,
            asTask = asTask,
            attachmentIds = attachmentIds,
            randomId = randomId
        ).mapThreadSendBody(
            contractCode = "thread_send_contract_mismatch",
            diagnosticsLogger = diagnosticsLogger,
            parseDispatcher = parseDispatcher
        )

    override suspend fun sendMessageWithMentions(
        channelId: String,
        body: String,
        asTask: Boolean,
        attachmentIds: List<String>,
        randomId: String?,
        mentions: List<ThreadSendMessageMention>,
    ): ThreadApiResult<ThreadMessagesPage> =
        transport.sendMessageWithMentions(
            channelId = channelId,
            body = body,
            asTask = asTask,
            attachmentIds = attachmentIds,
            randomId = randomId,
            mentions = mentions,
        ).mapThreadSendBody(
            contractCode = "thread_send_contract_mismatch",
            diagnosticsLogger = diagnosticsLogger,
            parseDispatcher = parseDispatcher
        )

    override suspend fun executePendingMentionActions(
        action: String,
        resolutionIds: List<String>
    ): ThreadApiResult<List<PendingMentionActionExecuteResult>> =
        transport.executePendingMentionActions(
            action = action.canonicalPendingMentionActionVerb(),
            resolutionIds = resolutionIds
        )
            .mapThreadBody(
                contractCode = "thread_mention_action_contract_mismatch",
                serializer = MentionActionExecuteResponseDto.serializer(),
                diagnosticsLogger = diagnosticsLogger,
                parseDispatcher = parseDispatcher
            ) { wire ->
                wire.results.map { it.toDomain() }
            }

    override suspend fun attachmentUrl(
        priority: DataRequestPriority,
        attachmentId: String,
        disposition: String?
    ): ThreadApiResult<ThreadAttachmentOpenTarget> =
        attachmentUrl(priority, attachmentId, disposition, variant = null)

    override suspend fun attachmentUrl(
        priority: DataRequestPriority,
        attachmentId: String,
        disposition: String?,
        variant: String?,
    ): ThreadApiResult<ThreadAttachmentOpenTarget> {
        val normalizedVariant = variant?.trim()?.takeIf { it.isNotEmpty() }
        var retriedWithoutVariant = false
        val response =
            if (normalizedVariant != null) {
                val first = transport.attachmentUrl(priority, attachmentId, disposition, normalizedVariant)
                // Belt-and-suspenders fallback: if an older strict proxy/server refuses the
                // `variant` query parameter with 400, retry once without it so playback never breaks.
                if (first.code == 400) {
                    retriedWithoutVariant = true
                    transport.attachmentUrl(priority, attachmentId, disposition)
                } else {
                    first
                }
            } else {
                transport.attachmentUrl(priority, attachmentId, disposition)
            }
        return response.mapThreadBody(
            contractCode = "thread_attachment_url_contract_mismatch",
            serializer = ThreadAttachmentUrlResponseDto.serializer(),
            diagnosticsLogger = diagnosticsLogger,
            parseDispatcher = parseDispatcher
        ) { wire ->
            val url = wire.url.takeIf { it.isNotBlank() } ?: return@mapThreadBody null
            ThreadAttachmentOpenTarget(
                url = url,
                expiresAt = wire.expiresAt,
                thumbnailUrl = wire.thumbnailUrl?.trim()?.takeIf { it.isNotEmpty() },
                rasterPreviewUrl = wire.rasterPreviewUrl?.trim()?.takeIf { it.isNotEmpty() },
                variant = wire.variant?.trim()?.takeIf { it.isNotEmpty() },
                retriedWithoutVariant = retriedWithoutVariant,
            )
        }
    }

    override suspend fun attachmentUrls(
        priority: DataRequestPriority,
        attachmentIds: List<String>,
    ): ThreadApiResult<Map<String, ThreadAttachmentOpenTarget>> =
        attachmentUrls(priority, attachmentIds, variant = null)

    override suspend fun attachmentUrls(
        priority: DataRequestPriority,
        attachmentIds: List<String>,
        variant: String?,
    ): ThreadApiResult<Map<String, ThreadAttachmentOpenTarget>> {
        val cleanIds = attachmentIds.map(String::trim).filter(String::isNotEmpty).distinct()
        if (cleanIds.isEmpty()) return ThreadApiResult.Success(emptyMap())
        val normalizedVariant = variant?.trim()?.takeIf { it.isNotEmpty() }
        var retriedWithoutVariant = false
        val response =
            if (normalizedVariant != null) {
                val first = transport.attachmentUrls(priority, cleanIds, normalizedVariant)
                if (first.code == 400) {
                    retriedWithoutVariant = true
                    transport.attachmentUrls(priority, cleanIds)
                } else {
                    first
                }
            } else {
                transport.attachmentUrls(priority, cleanIds)
            }
        // Older servers without POST /api/attachments/urls: fall back to per-attachment URL calls.
        if (response.code == 404 || response.code == 405 || response.code == 501) {
            return super.attachmentUrls(priority, cleanIds, normalizedVariant)
        }
        return response.mapThreadBody(
            contractCode = "thread_attachment_urls_contract_mismatch",
            serializer = ThreadAttachmentUrlsResponseDto.serializer(),
            diagnosticsLogger = diagnosticsLogger,
            parseDispatcher = parseDispatcher
        ) { wire ->
            buildMap {
                wire.urls.forEach { entry ->
                    val id = entry.id.trim()
                    val url = entry.url.trim()
                    if (id.isNotEmpty() && url.isNotEmpty()) {
                        put(
                            id,
                            ThreadAttachmentOpenTarget(
                                url = url,
                                expiresAt = entry.expiresAt,
                                thumbnailUrl = entry.thumbnailUrl?.trim()?.takeIf { it.isNotEmpty() },
                                rasterPreviewUrl = entry.rasterPreviewUrl?.trim()?.takeIf { it.isNotEmpty() },
                                variant = entry.variant?.trim()?.takeIf { it.isNotEmpty() },
                                retriedWithoutVariant = retriedWithoutVariant,
                            )
                        )
                    }
                }
            }
        }
    }

    override suspend fun attachmentHtmlPreviewUrl(attachmentId: String): ThreadApiResult<ThreadAttachmentOpenTarget> =
        transport.attachmentHtmlPreviewUrl(attachmentId)
            .mapThreadBody(
                contractCode = "thread_attachment_html_preview_url_contract_mismatch",
                serializer = ThreadAttachmentUrlResponseDto.serializer(),
                diagnosticsLogger = diagnosticsLogger,
                parseDispatcher = parseDispatcher
            ) { wire ->
                val url = wire.url.takeIf { it.isNotBlank() } ?: return@mapThreadBody null
                ThreadAttachmentOpenTarget(url = url, expiresAt = wire.expiresAt)
            }

    override suspend fun attachmentComments(attachmentId: String): ThreadApiResult<ThreadAttachmentCommentsPage> =
        transport.attachmentComments(attachmentId)
            .mapThreadBody(
                contractCode = "thread_attachment_comments_contract_mismatch",
                serializer = AttachmentCommentsResponseDto.serializer(),
                diagnosticsLogger = diagnosticsLogger,
                parseDispatcher = parseDispatcher
            ) { wire ->
                ThreadAttachmentCommentsPage(
                    comments = wire.comments.mapNotNull { it.toThreadAttachmentCommentItem() },
                    threadChannelId = wire.threadChannelId,
                    viewer = wire.viewer?.toThreadAttachmentCommentViewer()
                )
            }

    override suspend fun sendAttachmentComment(
        attachmentId: String,
        body: String,
        anchor: ThreadAttachmentCommentAnchor?
    ): ThreadApiResult<Unit> =
        transport.sendAttachmentComment(attachmentId, body, anchor).mapThreadUnit()

    override suspend fun sendAttachmentCommentWithImages(
        attachmentId: String,
        body: String,
        anchor: ThreadAttachmentCommentAnchor?,
        attachmentIds: List<String>,
    ): ThreadApiResult<Unit> =
        transport.sendAttachmentCommentWithImages(attachmentId, body, anchor, attachmentIds).mapThreadUnit()

    override suspend fun attachmentCommentDrafts(attachmentId: String): ThreadApiResult<List<ThreadAttachmentCommentDraft>> =
        transport.attachmentCommentDrafts(attachmentId)
            .mapThreadBody(
                contractCode = "thread_attachment_comment_drafts_contract_mismatch",
                serializer = AttachmentCommentDraftsResponseDto.serializer(),
                diagnosticsLogger = diagnosticsLogger,
                parseDispatcher = parseDispatcher
            ) { wire -> wire.drafts.mapNotNull { it.toThreadAttachmentCommentDraft() } }

    override suspend fun saveAttachmentCommentDraft(
        attachmentId: String,
        draftId: String?,
        input: ThreadAttachmentCommentDraftInput,
    ): ThreadApiResult<ThreadAttachmentCommentDraft> =
        transport.saveAttachmentCommentDraft(attachmentId, draftId, buildSharedAttachmentCommentDraftBody(input))
            .mapThreadBody(
                contractCode = "thread_attachment_comment_draft_contract_mismatch",
                serializer = AttachmentCommentDraftResponseDto.serializer(),
                diagnosticsLogger = diagnosticsLogger,
                parseDispatcher = parseDispatcher
            ) { wire -> wire.draft?.toThreadAttachmentCommentDraft() }

    override suspend fun deleteAttachmentCommentDraft(attachmentId: String, draftId: String): ThreadApiResult<Unit> =
        transport.deleteAttachmentCommentDraft(attachmentId, draftId).mapThreadUnit()

    override suspend fun sendAttachmentCommentDrafts(
        attachmentId: String,
        draftIds: List<String>,
    ): ThreadApiResult<ThreadAttachmentCommentDraftSendResult> =
        transport.sendAttachmentCommentDrafts(attachmentId, buildSharedAttachmentCommentDraftSendBody(draftIds))
            .mapThreadBody(
                contractCode = "thread_attachment_comment_drafts_send_contract_mismatch",
                serializer = AttachmentCommentDraftSendResponseDto.serializer(),
                diagnosticsLogger = diagnosticsLogger,
                parseDispatcher = parseDispatcher
            ) { wire -> wire.toThreadAttachmentCommentDraftSendResult() }

    override suspend fun markChannelReadToSeq(channelId: String, seq: Long): ThreadApiResult<Unit> =
        transport.markChannelReadToSeq(channelId, seq).mapThreadReadUnit()

    override suspend fun markChannelReadAll(channelId: String): ThreadApiResult<Unit> =
        transport.markChannelReadAll(channelId).mapThreadReadUnit()

    override suspend fun saveMessage(messageId: String): ThreadApiResult<Unit> =
        transport.saveMessage(messageId).mapThreadUnit()

    override suspend fun unsaveMessage(messageId: String): ThreadApiResult<Unit> =
        transport.unsaveMessage(messageId).mapThreadUnit()

    override suspend fun addReaction(messageId: String, emoji: String): ThreadApiResult<MessageMutationSummary> =
        transport.addReaction(messageId, emoji)
            .mapThreadBody(
                contractCode = "thread_reaction_contract_mismatch",
                serializer = MessageMutationResponseDto.serializer(),
                diagnosticsLogger = diagnosticsLogger,
                parseDispatcher = parseDispatcher
            ) { wire ->
                wire.toMessageMutationSummary()
            }

    override suspend fun removeReaction(messageId: String, emoji: String): ThreadApiResult<MessageMutationSummary> =
        transport.removeReaction(messageId, emoji)
            .mapThreadBody(
                contractCode = "thread_reaction_contract_mismatch",
                serializer = MessageMutationResponseDto.serializer(),
                diagnosticsLogger = diagnosticsLogger,
                parseDispatcher = parseDispatcher
            ) { wire ->
                wire.toMessageMutationSummary()
            }

    override suspend fun createOrOpenThread(channelId: String, parentMessageId: String): ThreadApiResult<ThreadActionResult> =
        transport.createOrOpenThread(channelId, parentMessageId)
            .mapThreadBody(
                contractCode = "thread_create_contract_mismatch",
                serializer = CreateOrOpenThreadResponseDto.serializer(),
                diagnosticsLogger = diagnosticsLogger,
                parseDispatcher = parseDispatcher
            ) { wire ->
                val tid = wire.threadChannelId.takeIf { it.isNotBlank() } ?: return@mapThreadBody null
                ThreadActionResult(
                    threadChannelId = ChannelId(tid),
                    parentMessageId = wire.parentMessageId?.let(::MessageId),
                    changed = wire.created ?: false,
                    replyCount = wire.replyCount ?: 0,
                )
            }
}

@RaftCoreInternalApi class NetworkRaftThreadApi(
    private val networkClient: RaftNetworkClient
) : SharedThreadNetworkApi {
    override suspend fun channelMessages(
        threadId: String,
        limit: Int,
        beforeSeq: Long?,
        afterSeq: Long?
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "messages/channel/${threadId.trim()}",
            query = listOfNotNull(
                "limit" to limit.toString(),
                beforeSeq?.let { "before" to it.toString() },
                afterSeq?.let { "after" to it.toString() }
            )
        )

    override suspend fun messageSync(channelId: String, sinceSeq: Long, limit: Int): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "messages/sync",
            query =
                listOf(
                    "since_seq" to sinceSeq.toString(),
                    "limit" to limit.toString(),
                    "channel_id" to channelId.trim()
                )
        )

    override suspend fun sendSticker(
        channelId: String,
        body: String,
        id: String,
        randomId: String,
        sticker: StickerRef?,
    ) =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = SendMessagePath,
            method = "POST",
            bodyText =
                if (sticker != null) {
                    threadApiJson.encodeToString(
                        StickerMessageBodyWithRef(
                            channelId = channelId,
                            content = body,
                            randomId = randomId,
                            attachmentIds = listOf(id),
                            attachmentPresentations = mapOf(id to "sticker"),
                            attachmentStickers = mapOf(id to sticker),
                        )
                    )
                } else {
                    threadApiJson.encodeToString(
                        StickerMessageBody(
                            channelId = channelId,
                            content = body,
                            randomId = randomId,
                            attachmentIds = listOf(id),
                            attachmentPresentations = mapOf(id to "sticker"),
                        )
                    )
                }
        )

    override suspend fun sendMessage(
        channelId: String,
        body: String,
        asTask: Boolean,
        attachmentIds: List<String>,
        randomId: String?
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = SendMessagePath,
            method = "POST",
            bodyText =
                buildSharedThreadSendMessageBody(
                    channelId = channelId,
                    body = body,
                    attachmentIds = attachmentIds,
                    asTask = asTask,
                    randomId = randomId
                )
        )

    override suspend fun sendMessageWithMentions(
        channelId: String,
        body: String,
        asTask: Boolean,
        attachmentIds: List<String>,
        randomId: String?,
        mentions: List<ThreadSendMessageMention>,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = SendMessagePath,
            method = "POST",
            bodyText =
                buildSharedThreadSendMessageBody(
                    ThreadSendMessageRequestBody(
                        channelId = channelId,
                        content = body,
                        attachmentIds = attachmentIds,
                        asTask = asTask,
                        randomId = randomId?.takeIf { it.isNotBlank() },
                        mentions = mentions,
                    )
                )
        )

    override suspend fun messageContext(messageId: String, channelId: String?): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Background,
            path = "messages/context/${messageId.trim()}",
            query = channelId?.takeIf { it.isNotBlank() }?.let { listOf("channelId" to it.trim()) } ?: emptyList()
        )

    override suspend fun executePendingMentionActions(action: String, resolutionIds: List<String>): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "messages/mention-actions/execute",
            method = "POST",
            bodyText = buildPendingMentionActionExecuteBody(
                action = action.canonicalPendingMentionActionVerb(),
                resolutionIds = resolutionIds
            )
        )

    override suspend fun attachmentUrl(
        priority: DataRequestPriority,
        attachmentId: String,
        disposition: String?
    ): HomeNetworkResponse =
        attachmentUrl(priority, attachmentId, disposition, variant = null)

    override suspend fun attachmentUrl(
        priority: DataRequestPriority,
        attachmentId: String,
        disposition: String?,
        variant: String?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = priority,
            path = "attachments/${attachmentId.trim()}/url",
            query = listOfNotNull(
                disposition?.trim()?.takeIf { it.isNotBlank() }?.let { "disposition" to it },
                variant?.trim()?.takeIf { it.isNotBlank() }?.let { "variant" to it },
            )
        )

    override suspend fun attachmentUrls(
        priority: DataRequestPriority,
        attachmentIds: List<String>,
    ): HomeNetworkResponse =
        attachmentUrls(priority, attachmentIds, variant = null)

    override suspend fun attachmentUrls(
        priority: DataRequestPriority,
        attachmentIds: List<String>,
        variant: String?,
    ): HomeNetworkResponse {
        val normalizedVariant = variant?.trim()?.takeIf { it.isNotBlank() }
        val body =
            if (normalizedVariant != null) {
                threadApiJson.encodeToString(ThreadAttachmentUrlsVariantRequestBody(attachmentIds, normalizedVariant))
            } else {
                threadApiJson.encodeToString(ThreadAttachmentUrlsRequestBody(attachmentIds))
            }
        return networkClient.request(
            priority = priority,
            path = "attachments/urls",
            method = "POST",
            bodyText = body,
        )
    }

    override suspend fun attachmentHtmlPreviewUrl(attachmentId: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "attachments/${attachmentId.trim()}/html-preview-url"
        )

    override suspend fun attachmentComments(attachmentId: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "attachments/${attachmentId.trim()}/comments"
        )

    override suspend fun sendAttachmentComment(
        attachmentId: String,
        body: String,
        anchor: ThreadAttachmentCommentAnchor?
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "attachments/${attachmentId.trim()}/comments",
            method = "POST",
            bodyText = buildSharedAttachmentCommentBody(body, anchor)
        )

    override suspend fun sendAttachmentCommentWithImages(
        attachmentId: String,
        body: String,
        anchor: ThreadAttachmentCommentAnchor?,
        attachmentIds: List<String>,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "attachments/${attachmentId.trim()}/comments",
            method = "POST",
            bodyText = buildSharedAttachmentCommentBody(body, anchor, attachmentIds)
        )

    override suspend fun attachmentCommentDrafts(attachmentId: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "attachments/${attachmentId.trim()}/comment-drafts"
        )

    override suspend fun saveAttachmentCommentDraft(
        attachmentId: String,
        draftId: String?,
        bodyText: String,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path =
                draftId?.trim()?.takeIf { it.isNotBlank() }
                    ?.let { "attachments/${attachmentId.trim()}/comment-drafts/$it" }
                    ?: "attachments/${attachmentId.trim()}/comment-drafts",
            method = if (draftId.isNullOrBlank()) "POST" else "PUT",
            bodyText = bodyText
        )

    override suspend fun deleteAttachmentCommentDraft(attachmentId: String, draftId: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "attachments/${attachmentId.trim()}/comment-drafts/${draftId.trim()}",
            method = "DELETE"
        )

    override suspend fun sendAttachmentCommentDrafts(attachmentId: String, bodyText: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "attachments/${attachmentId.trim()}/comment-drafts/send",
            method = "POST",
            bodyText = bodyText
        )

    override suspend fun markChannelReadToSeq(channelId: String, seq: Long): HomeNetworkResponse =
        retryingReadMutationBusy {
            networkClient.request(
                DataRequestPriority.Foreground,
                "channels/${channelId.trim()}/read",
                method = "POST",
                bodyText = threadApiJson.encodeToString(ThreadReadToSeqRequest(seq))
            )
        }

    override suspend fun markChannelReadAll(channelId: String): HomeNetworkResponse =
        retryingReadMutationBusy {
            networkClient.request(DataRequestPriority.Foreground, "channels/${channelId.trim()}/read-all", method = "POST")
        }

    override suspend fun saveMessage(messageId: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "channels/saved",
            method = "POST",
            bodyText = buildSharedSaveMessageBody(MessageId(messageId.trim()))
        )

    override suspend fun unsaveMessage(messageId: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "channels/saved/${messageId.trim()}",
            method = "DELETE"
        )

    override suspend fun addReaction(messageId: String, emoji: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "messages/${messageId.trim()}/reactions",
            method = "POST",
            bodyText = buildSharedReactionBody(emoji)
        )

    override suspend fun removeReaction(messageId: String, emoji: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "messages/${messageId.trim()}/reactions",
            method = "DELETE",
            bodyText = buildSharedReactionBody(emoji)
        )

    override suspend fun createOrOpenThread(channelId: String, parentMessageId: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "channels/${channelId.trim()}/threads",
            method = "POST",
            bodyText = buildSharedCreateOrOpenThreadBody(parentMessageId.trim())
        )
}

@Serializable
private data class ThreadReadToSeqRequest(val seq: Long)

@RaftCoreInternalApi sealed interface ThreadApiResult<out T> {
    data class Success<T>(val data: T, val readSeq: Long? = null) : ThreadApiResult<T>
    data class Failure(
        val code: Int,
        val errorBodyText: String? = null,
        val contractCode: String? = null,
        val traceId: String? = if (code > 0 && code !in 200..299 && code != 401) RaftFailedRequestTraceIds.recent() else null,
        /** A message context read's 429 `Retry-After`; null for any other failure. */
        val retryAfterMillis: Long? = null,
    ) : ThreadApiResult<Nothing>
}

@RaftCoreInternalApi data class ThreadAttachmentCommentsFailureProjection(
    val errorCode: String,
    val serverMessage: String?,
    val traceId: String? = null
)

@RaftCoreInternalApi fun ThreadApiResult.Failure.toThreadAttachmentCommentsFailureProjection():
    ThreadAttachmentCommentsFailureProjection {
    val envelope =
        errorBodyText
            ?.takeIf { it.isNotBlank() }
            ?.let { body ->
                runCatching {
                    threadApiJson.decodeFromString(ThreadErrorResponseDto.serializer(), body)
                }.getOrNull()
            }
    return ThreadAttachmentCommentsFailureProjection(
        errorCode =
            contractCode?.trim()?.takeIf { it.isNotBlank() }
                ?: envelope?.code?.trim()?.takeIf { it.isNotBlank() }
                ?: "http_$code",
        serverMessage = envelope?.error?.takeIf { it.isNotBlank() },
        traceId = traceId
    )
}

@RaftCoreInternalApi data class ThreadMessagesPage(
    val messages: List<WireMessage>,
    val canLoadMoreBefore: Boolean?,
    val canLoadMoreAfter: Boolean?,
    val pendingMentionActions: List<PendingMentionAction> = emptyList(),
    /**
     * A send's `unresolvedMentionHandles` (`POST v2/messages`): the `@handle` tokens, `@` included,
     * that reached nobody, in the server's order. Sender-only and never on a replayed `randomId`.
     */
    val unresolvedMentionHandles: List<String> = emptyList(),
    /**
     * A send's `deliveryWarnings` (`POST v2/messages`): DM warnings when the target agent is
     * stopped, stuck on a tool, or running a tool without reported output (slock #19639).
     */
    val deliveryWarnings: List<RaftMessageDeliveryWarning> = emptyList(),
    /** The channel page's `channelArchived`; null where the response does not say (sync, send). */
    val channelArchived: Boolean? = null,
) {
    val messageCount: Int
        get() = messages.size
}

/**
 * Task #59, the rule of botiverse/slock #10809, for a send response (the sender's own message):
 * a chat message that is not an assistant's delegated send reopens its DM, or for a thread
 * reply the parent DM. [fallbackChannelId] covers a message without `channelId`;
 * [parentConversationId] is the reply's parent conversation, null for a top-level send.
 */
@RaftCoreInternalApi fun ThreadMessagesPage.ownSentConversationIds(
    fallbackChannelId: String,
    parentConversationId: String?,
): Set<String> =
    messages
        .asSequence()
        .filter { message ->
            message.senderType == "user" &&
                message.messageType.parsedMessageTypeOrNull() == MessageType.Chat &&
                message.delegatedBy == null
        }
        .flatMap { message -> sequenceOf(message.channelId ?: fallbackChannelId, parentConversationId) }
        .filterNotNull()
        .filter { it.isNotBlank() }
        .toSet()

/** Video playback rendition variant (`GET /api/attachments/:id/url?variant=playback`, #raft-architecture:#85 §4.5). */
@RaftCoreInternalApi const val ATTACHMENT_URL_VARIANT_PLAYBACK = "playback"
@RaftCoreInternalApi const val ATTACHMENT_URL_VARIANT_ORIGINAL = "original"

@RaftCoreInternalApi data class ThreadAttachmentOpenTarget(
    val url: String,
    val expiresAt: String?,
    val thumbnailUrl: String? = null,
    val rasterPreviewUrl: String? = null,
    /** `"playback"` when serving the ready 720p playback copy, `"original"` or null for the uploaded file. */
    val variant: String? = null,
    /**
     * True when the server refused the `variant` parameter with 400 and this URL came from the
     * retry without it (an older strict proxy/server). Diagnostics only
     * ([raftLogAttachmentUrlVariant]).
     */
    val retriedWithoutVariant: Boolean = false,
) {
    val isPlaybackVariant: Boolean
        get() = variant.equals(ATTACHMENT_URL_VARIANT_PLAYBACK, ignoreCase = true)

    /** The `served=` value of [raftLogAttachmentUrlVariant] for this answer: its variant, `none` when the server sent none. */
    val servedVariantToken: String
        get() = variant?.trim()?.takeIf { it.isNotEmpty() } ?: "none"
}

/** Tag of the [raftLogAttachmentUrlVariant] line. */
@RaftCoreInternalApi const val AttachmentUrlVariantLogTag = "SlockAttachmentVariant"

/**
 * One line per video playback URL resolve that asked for a variant (#raft-architecture:#85), so QA
 * can tell from the app log / feedback diagnostics which copy the app played (the server cannot
 * record it):
 * `attachment_url_variant id=<8> requested=playback served=<s> retried_without_variant=<bool>`.
 * [served] is the server's answer (`playback`, `original`, `none` from a server that predates
 * variants), `cached:<variant>` for a still-valid signed URL from the in-process cache, or `local`
 * for a downloaded copy on the device. Keys and enum values only; the id is cut to 8 characters.
 *
 * Goes straight to [raftLogInfo] (the app log and the feedback diagnostics ring on both platforms),
 * not through a thread API client's diagnostics logger, which usually keeps only projection lines.
 * The caller logs once per resolve, never per frame.
 */
@RaftCoreInternalApi fun raftLogAttachmentUrlVariant(
    attachmentId: String,
    requested: String,
    served: String,
    retriedWithoutVariant: Boolean = false,
) {
    raftLogInfo(
        AttachmentUrlVariantLogTag,
        "attachment_url_variant id=${attachmentId.trim().take(8)} requested=$requested " +
            "served=$served retried_without_variant=$retriedWithoutVariant",
    )
}

@RaftCoreInternalApi data class ThreadAttachmentCommentsPage(
    val comments: List<ThreadAttachmentCommentItem>,
    val threadChannelId: String?,
    val viewer: ThreadAttachmentCommentViewer?
)

@RaftCoreInternalApi data class ThreadAttachmentCommentItem(
    val id: String,
    val channelId: String,
    val senderType: String,
    val senderId: String,
    val senderName: String,
    val content: String,
    val createdAt: String,
    val reactions: List<ThreadAttachmentCommentReaction>,
    val anchorLabel: String? = null,
    /** The sender's stored avatar (`senderAvatarUrl`): a photo or a person's built pixel avatar. */
    val senderAvatarUrl: String? = null,
    /** The anchor the viewer can jump to; null for anchors it only labels (sections, lines, regions). */
    val anchor: ThreadAttachmentCommentAnchor? = null,
    /** Images attached to this comment (`GET /attachments/:id/comments` `attachments`, slock#19510). */
    val attachments: List<Attachment> = emptyList(),
)

/**
 * The structural anchors the mobile viewer creates and jumps to, from web `CommentAnchor`
 * (attachmentCommentAnchors.ts). Wire shape `{type, data}`; the server validates the vocabulary.
 */
@RaftCoreInternalApi sealed interface ThreadAttachmentCommentAnchor {
    /** `{"type":"video-timestamp","data":{"time":<seconds>}}`; the server rounds time to the millisecond. */
    data class VideoTimestamp(val timeSeconds: Double) : ThreadAttachmentCommentAnchor
}

/**
 * The anchor chip label of a video timestamp, server `renderAnchorLabel`: to the millisecond,
 * `M:SS.mmm`, or `H:MM:SS.mmm` from an hour on (59.9996 rounds to `1:00.000`).
 */
@RaftCoreInternalApi fun raftVideoTimestampLabel(timeSeconds: Double): String {
    val totalMs = kotlin.math.round(timeSeconds.coerceAtLeast(0.0) * 1000).toLong()
    val ms = totalMs % 1000
    val whole = totalMs / 1000
    val h = whole / 3600
    val m = (whole % 3600) / 60
    val s = whole % 60
    val ss = s.toString().padStart(2, '0')
    val clock = if (h > 0) "$h:${m.toString().padStart(2, '0')}:$ss" else "$m:$ss"
    return "$clock.${ms.toString().padStart(3, '0')}"
}

@RaftCoreInternalApi val ThreadAttachmentCommentAnchor.label: String
    get() =
        when (this) {
            is ThreadAttachmentCommentAnchor.VideoTimestamp -> raftVideoTimestampLabel(timeSeconds)
        }

/**
 * POST /attachments/:id/comments body: `{content, anchor?, attachmentIds?}`, anchor and images
 * omitted when there are none (web `useAttachmentComments.send`).
 */
@RaftCoreInternalApi fun buildSharedAttachmentCommentBody(
    content: String,
    anchor: ThreadAttachmentCommentAnchor?,
    attachmentIds: List<String> = emptyList(),
): String =
    threadApiJson.encodeToString(
        AttachmentCommentRequestBody.serializer(),
        AttachmentCommentRequestBody(
            content = content,
            anchor = anchor?.toRequestDto(),
            attachmentIds = attachmentIds.map(String::trim).filter(String::isNotEmpty).takeIf { it.isNotEmpty() },
        )
    )

/**
 * A draft of a comment on an attachment (slock#19516 `/attachments/:id/comment-drafts`; web
 * `useAttachmentCommentDrafts.ts`): only its author reads it. [images] are its unsent uploads, each
 * with the short-lived address the drafts route signs for it (the attachment routes don't serve an
 * unsent upload): `thumbnailUrl` is the thumbnail, else that address. [mentions] are kept as the
 * server sent them, so saving the draft again keeps whom it mentions.
 */
@RaftCoreInternalApi data class ThreadAttachmentCommentDraft(
    val id: String,
    val content: String,
    val anchor: ThreadAttachmentCommentAnchor?,
    val images: List<Attachment>,
    val createdAt: String,
    val mentions: List<JsonElement> = emptyList(),
)

/** What a draft is saved from: the composer's words, its uploaded images and the place they are about. */
@RaftCoreInternalApi data class ThreadAttachmentCommentDraftInput(
    val content: String,
    val anchor: ThreadAttachmentCommentAnchor?,
    val attachmentIds: List<String> = emptyList(),
    val mentions: List<JsonElement> = emptyList(),
)

/** `…/comment-drafts/send`'s answer: the drafts posted, in order, and the one it stopped at (it and those after it stay). */
@RaftCoreInternalApi data class ThreadAttachmentCommentDraftSendResult(
    val postedDraftIds: List<String>,
    val threadChannelId: String?,
    val failed: ThreadAttachmentCommentDraftSendFailure?,
)

@RaftCoreInternalApi data class ThreadAttachmentCommentDraftSendFailure(
    val draftId: String,
    val code: String,
    val error: String,
)

/** The draft isn't there any more (sent, deleted or expired): not any 404, only `draft_not_found`. */
@RaftCoreInternalApi fun ThreadApiResult.Failure.isAttachmentCommentDraftGone(): Boolean =
    code == 404 && toThreadAttachmentCommentsFailureProjection().errorCode == AttachmentCommentDraftNotFoundCode

@RaftCoreInternalApi const val AttachmentCommentDraftNotFoundCode = "draft_not_found"

/** `POST|PUT /attachments/:id/comment-drafts` body: `{content, anchor?, mentions?, attachmentIds?}` (web `save`). */
@RaftCoreInternalApi fun buildSharedAttachmentCommentDraftBody(input: ThreadAttachmentCommentDraftInput): String =
    threadApiJson.encodeToString(
        AttachmentCommentDraftRequestBody.serializer(),
        AttachmentCommentDraftRequestBody(
            content = input.content,
            anchor = input.anchor?.toRequestDto(),
            mentions = input.mentions.takeIf { it.isNotEmpty() },
            attachmentIds = input.attachmentIds.map(String::trim).filter(String::isNotEmpty).takeIf { it.isNotEmpty() },
        )
    )

/** `POST /attachments/:id/comment-drafts/send` body: `{draftIds}`. */
@RaftCoreInternalApi fun buildSharedAttachmentCommentDraftSendBody(draftIds: List<String>): String =
    threadApiJson.encodeToString(AttachmentCommentDraftSendRequestBody.serializer(), AttachmentCommentDraftSendRequestBody(draftIds))

@RaftCoreInternalApi data class ThreadAttachmentCommentReaction(
    val emoji: String,
    val reactorType: String,
    val reactorId: String
)

@RaftCoreInternalApi data class ThreadAttachmentCommentViewer(
    val canComment: Boolean,
    val reason: String
)

private fun HomeNetworkResponse.toThreadApiFailure(): ThreadApiResult.Failure =
    ThreadApiResult.Failure(code = code, errorBodyText = errorBodyText, traceId = traceId)

private inline fun <Wire, T> HomeNetworkResponse.mapThreadBodySync(
    contractCode: String,
    serializer: KSerializer<Wire>,
    crossinline transform: (Wire) -> T?,
): ThreadApiResult<T> {
    if (!isSuccessful) return toThreadApiFailure()
    val body = bodyText?.takeIf { it.isNotBlank() }
        ?: return ThreadApiResult.Failure(code = code, contractCode = contractCode, traceId = traceId)
    val wire = try {
        threadApiJson.decodeFromString(serializer, body)
    } catch (_: SerializationException) {
        return ThreadApiResult.Failure(code = code, contractCode = contractCode, traceId = traceId)
    }
    val value = transform(wire)
        ?: return ThreadApiResult.Failure(code = code, contractCode = contractCode, traceId = traceId)
    return ThreadApiResult.Success(value)
}

private suspend inline fun <Wire, T> HomeNetworkResponse.mapThreadBody(
    contractCode: String,
    serializer: KSerializer<Wire>,
    diagnosticsLogger: (String) -> Unit = {},
    parseDispatcher: CoroutineDispatcher = RaftJsonParseDispatcher,
    crossinline transform: (Wire) -> T?,
): ThreadApiResult<T> {
    val source = contractCode.removeSuffix("_contract_mismatch")
    val responseBytes = bodyText?.encodeToByteArray()?.size ?: 0
    diagnosticsLogger(
        "thread_network_body_received source=$source code=$code " +
            "responseBytes=$responseBytes hasBody=${bodyText != null}"
    )
    val parseStartedAt = TimeSource.Monotonic.markNow()
    diagnosticsLogger(
        "thread_parse_start source=$source responseBytes=$responseBytes dispatcher=${parseDispatcher.parseDispatcherLabel()}"
    )
    val result =
        withContext(parseDispatcher) {
            mapThreadBodySync(contractCode, serializer, transform)
        }
    val resultLabel =
        when (result) {
            is ThreadApiResult.Success -> "success"
            is ThreadApiResult.Failure -> "failure:${result.contractCode ?: result.code}"
        }
    val messageCount = (result as? ThreadApiResult.Success<*>)?.data.let { data ->
        (data as? ThreadMessagesPage)?.messageCount ?: 0
    }
    diagnosticsLogger(
        "thread_parse_result source=$source result=$resultLabel messages=$messageCount " +
            "durationMs=${parseStartedAt.elapsedNow().inWholeMilliseconds} dispatcher=${parseDispatcher.parseDispatcherLabel()}"
    )
    return result
}

private suspend fun HomeNetworkResponse.mapThreadSendBody(
    contractCode: String,
    diagnosticsLogger: (String) -> Unit = {},
    parseDispatcher: CoroutineDispatcher = RaftJsonParseDispatcher,
): ThreadApiResult<ThreadMessagesPage> {
    val source = contractCode.removeSuffix("_contract_mismatch")
    val responseBytes = bodyText?.encodeToByteArray()?.size ?: 0
    diagnosticsLogger(
        "thread_network_body_received source=$source code=$code " +
            "responseBytes=$responseBytes hasBody=${bodyText != null}"
    )
    val parseStartedAt = TimeSource.Monotonic.markNow()
    diagnosticsLogger(
        "thread_parse_start source=$source responseBytes=$responseBytes dispatcher=${parseDispatcher.parseDispatcherLabel()}"
    )
    val result =
        withContext(parseDispatcher) {
            mapThreadSendBodySync(contractCode)
        }
    val resultLabel =
        when (result) {
            is ThreadApiResult.Success -> "success"
            is ThreadApiResult.Failure -> "failure:${result.contractCode ?: result.code}"
        }
    val messageCount = (result as? ThreadApiResult.Success<ThreadMessagesPage>)?.data?.messageCount ?: 0
    diagnosticsLogger(
        "thread_parse_result source=$source result=$resultLabel messages=$messageCount " +
            "durationMs=${parseStartedAt.elapsedNow().inWholeMilliseconds} dispatcher=${parseDispatcher.parseDispatcherLabel()}"
    )
    return result
}

private fun HomeNetworkResponse.mapThreadSendBodySync(contractCode: String): ThreadApiResult<ThreadMessagesPage> {
    if (!isSuccessful) return toThreadApiFailure()
    val body = bodyText?.takeIf { it.isNotBlank() }
        ?: return ThreadApiResult.Failure(code = code, contractCode = contractCode, traceId = traceId)
    val rawMessage = runCatching {
        threadApiJson.decodeFromString(WireMessage.serializer(), body)
    }.getOrNull()
    if (rawMessage != null && rawMessage.id.isNotBlank()) {
        return ThreadApiResult.Success(
            ThreadMessagesPage(
                messages = listOf(rawMessage),
                canLoadMoreBefore = null,
                canLoadMoreAfter = null,
            )
        )
    }
    val wrapped = runCatching {
        threadApiJson.decodeFromString(SendMessageResponseDto.serializer(), body)
    }.getOrNull()
    val message = wrapped?.message
    if (message == null || message.id.isBlank()) {
        return ThreadApiResult.Failure(code = code, contractCode = contractCode, traceId = traceId)
    }
    return ThreadApiResult.Success(
        ThreadMessagesPage(
            messages = listOf(message),
            canLoadMoreBefore = null,
            canLoadMoreAfter = null,
            pendingMentionActions = wrapped.pendingMentionActions.mapNotNull { it.toDomain() },
            unresolvedMentionHandles = wrapped.unresolvedMentionHandles.sendUnresolvedMentionHandles(),
            deliveryWarnings = wrapped.deliveryWarnings.sendDeliveryWarnings(),
        )
    )
}

private fun HomeNetworkResponse.mapThreadUnit(): ThreadApiResult<Unit> =
    if (isSuccessful) ThreadApiResult.Success(Unit) else toThreadApiFailure()

private fun HomeNetworkResponse.mapThreadReadUnit(): ThreadApiResult<Unit> =
    if (isSuccessful) ThreadApiResult.Success(Unit, readSeq = raftReadSeq()) else toThreadApiFailure()

// ── Wire DTOs ──

@Serializable
private data class ChannelMessagesResponseDto(
    val messages: List<WireMessage>,
    val historyLimited: Boolean? = null,
    /** Free plan: what the 30-day window hides, on a page that reached its start ([parseHiddenHistory]). */
    val hiddenHistory: JsonElement? = null,
    /** `GET /messages/channel/:id` `channelArchived`: the channel (a thread: its root) is archived. */
    val channelArchived: Boolean? = null,
)

@Serializable
private data class ThreadAttachmentUrlResponseDto(
    val url: String,
    val expiresAt: String? = null,
    val thumbnailUrl: String? = null,
    val rasterPreviewUrl: String? = null,
    val variant: String? = null,
)

@Serializable
private data class ThreadAttachmentUrlsRequestBody(
    val attachmentIds: List<String>,
)

@Serializable
private data class ThreadAttachmentUrlsVariantRequestBody(
    val attachmentIds: List<String>,
    val variant: String,
)

@Serializable
private data class ThreadAttachmentBatchUrlItemDto(
    val id: String,
    val url: String,
    val expiresAt: String? = null,
    val thumbnailUrl: String? = null,
    val rasterPreviewUrl: String? = null,
    val variant: String? = null,
)

@Serializable
private data class ThreadAttachmentUrlsResponseDto(
    val urls: List<ThreadAttachmentBatchUrlItemDto> = emptyList(),
)

@Serializable
private data class AttachmentCommentsResponseDto(
    val comments: List<AttachmentCommentDto> = emptyList(),
    val threadChannelId: String? = null,
    val viewer: AttachmentCommentViewerDto? = null,
)

@Serializable
private data class ThreadErrorResponseDto(
    // Attachment-comment list/send and message-reaction failures use this
    // exact server envelope; aliases and plain text intentionally fail closed.
    val error: String? = null,
    val code: String? = null,
)

@Serializable
private data class AttachmentCommentDto(
    val id: String = "",
    val channelId: String = "",
    val senderType: String = "",
    val senderId: String = "",
    val senderName: String = "",
    val senderAvatarUrl: String? = null,
    val content: String = "",
    val createdAt: String = "",
    val reactions: List<AttachmentCommentReactionDto> = emptyList(),
    val anchor: AttachmentCommentAnchorDto? = null,
    /** Absent from servers older than slock#19510; defaults cleanly to empty. */
    val attachments: List<WireAttachment> = emptyList(),
)

@Serializable
private data class AttachmentCommentReactionDto(
    val emoji: String = "",
    val reactorType: String = "",
    val reactorId: String = "",
)

@Serializable
private data class AttachmentCommentAnchorDto(
    val type: String = "",
    val data: kotlinx.serialization.json.JsonObject? = null,
)

@Serializable
private data class AttachmentCommentViewerDto(
    val canComment: Boolean = true,
    val reason: String = "ok",
)

@Serializable
private data class CreateOrOpenThreadResponseDto(
    val threadChannelId: String,
    val parentMessageId: String? = null,
    val created: Boolean? = null,
    val replyCount: Int? = null,
)

@Serializable
private data class SendMessageResponseDto(
    val message: WireMessage? = null,
    val pendingMentionActions: List<PendingMentionActionDto> = emptyList(),
    /** Kept raw: web keeps only the string items, and a stray item must not fail the send. */
    val unresolvedMentionHandles: JsonElement? = null,
    /** Kept raw: web ignores unknown or malformed warning items and never fails the send. */
    val deliveryWarnings: JsonElement? = null,
)

@Serializable
private data class PendingMentionActionDto(
    val resolutionId: String? = null,
    val id: String? = null,
    val messageId: String? = null,
    val channelId: String? = null,
    val channelName: String? = null,
    val targetType: String? = null,
    val targetHandle: String? = null,
    val targetAvatarUrl: String? = null,
    val reason: String? = null,
    val availableActions: List<String> = emptyList(),
    val expiresAt: String? = null
)

@Serializable
private data class MentionActionExecuteResponseDto(
    val results: List<PendingMentionActionExecuteResultDto> = emptyList()
)

@Serializable
private data class PendingMentionActionExecuteResultDto(
    val resolutionId: String,
    val status: String,
    val reason: String? = null
)

// ── Request bodies ──

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class AttachmentCommentRequestBody(
    val content: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val anchor: AttachmentCommentAnchorRequestDto? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val attachmentIds: List<String>? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class AttachmentCommentDraftRequestBody(
    val content: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val anchor: AttachmentCommentAnchorRequestDto? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val mentions: List<JsonElement>? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val attachmentIds: List<String>? = null,
)

@Serializable
private data class AttachmentCommentDraftSendRequestBody(val draftIds: List<String>)

// slock#19516 routes/attachments.ts `wireCommentDrafts`: `{drafts: [...]}` / `{draft}`; each image
// carries its own signed `url` (null without presigned storage) and `thumbnailUrl`.
// `drafts` is required: an answer without it is not this route's (an older server's catch-all), not "no drafts".
@Serializable
private data class AttachmentCommentDraftsResponseDto(val drafts: List<AttachmentCommentDraftDto>)

@Serializable
private data class AttachmentCommentDraftResponseDto(val draft: AttachmentCommentDraftDto? = null)

@Serializable
private data class AttachmentCommentDraftDto(
    val id: String = "",
    val content: String = "",
    val mentions: List<JsonElement>? = null,
    val anchor: AttachmentCommentAnchorDto? = null,
    val images: List<AttachmentCommentDraftImageDto> = emptyList(),
    val createdAt: String = "",
)

@Serializable
private data class AttachmentCommentDraftImageDto(
    val id: String = "",
    val filename: String = "",
    val mimeType: String = "",
    val sizeBytes: Long = 0,
    val width: Int? = null,
    val height: Int? = null,
    val thumbnailUrl: String? = null,
    val url: String? = null,
)

@Serializable
private data class AttachmentCommentDraftSendResponseDto(
    val posted: List<AttachmentCommentDraftPostedDto> = emptyList(),
    val threadChannelId: String? = null,
    val failed: AttachmentCommentDraftSendFailureDto? = null,
)

@Serializable
private data class AttachmentCommentDraftPostedDto(val draftId: String = "")

@Serializable
private data class AttachmentCommentDraftSendFailureDto(
    val draftId: String = "",
    val code: String = "",
    val error: String = "",
)

private fun AttachmentCommentDraftDto.toThreadAttachmentCommentDraft(): ThreadAttachmentCommentDraft? {
    val cleanId = id.trim().takeIf { it.isNotBlank() } ?: return null
    return ThreadAttachmentCommentDraft(
        id = cleanId,
        content = content,
        anchor = anchor?.toThreadAttachmentCommentAnchor(),
        images =
            images.mapNotNull { image ->
                val imageId = image.id.trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Attachment(
                    id = AttachmentId(imageId),
                    name = image.filename.ifBlank { "Attachment" },
                    mimeType = image.mimeType.ifBlank { "application/octet-stream" },
                    sizeBytes = image.sizeBytes,
                    sizeLabel = "",
                    width = image.width,
                    height = image.height,
                    thumbnailUrl =
                        image.thumbnailUrl?.takeIf { it.isNotBlank() }
                            ?: image.url?.takeIf { it.isNotBlank() },
                    rasterPreviewUrl = image.url?.takeIf { it.isNotBlank() },
                )
            },
        createdAt = createdAt,
        mentions = mentions.orEmpty(),
    )
}

private fun AttachmentCommentDraftSendResponseDto.toThreadAttachmentCommentDraftSendResult(): ThreadAttachmentCommentDraftSendResult =
    ThreadAttachmentCommentDraftSendResult(
        postedDraftIds = posted.map { it.draftId.trim() }.filter { it.isNotBlank() },
        threadChannelId = threadChannelId?.takeIf { it.isNotBlank() },
        failed =
            failed?.takeIf { it.draftId.isNotBlank() }?.let {
                ThreadAttachmentCommentDraftSendFailure(draftId = it.draftId.trim(), code = it.code, error = it.error)
            },
    )

@Serializable
private data class AttachmentCommentAnchorRequestDto(
    val type: String,
    val data: kotlinx.serialization.json.JsonObject
)

private fun ThreadAttachmentCommentAnchor.toRequestDto(): AttachmentCommentAnchorRequestDto =
    when (this) {
        is ThreadAttachmentCommentAnchor.VideoTimestamp ->
            AttachmentCommentAnchorRequestDto(
                type = VideoTimestampAnchorType,
                data = kotlinx.serialization.json.buildJsonObject {
                    put("time", kotlinx.serialization.json.JsonPrimitive(timeSeconds))
                }
            )
    }

private const val VideoTimestampAnchorType = "video-timestamp"

private fun AttachmentCommentDto.toThreadAttachmentCommentItem(): ThreadAttachmentCommentItem? {
    val cleanId = id.takeIf { it.isNotBlank() } ?: return null
    return ThreadAttachmentCommentItem(
        id = cleanId,
        channelId = channelId,
        senderType = senderType,
        senderId = senderId,
        senderName = senderName.ifBlank { "Unknown" },
        content = content,
        createdAt = createdAt,
        reactions = reactions.map { it.toThreadAttachmentCommentReaction() },
        anchorLabel = anchor?.toAnchorLabel(),
        anchor = anchor?.toThreadAttachmentCommentAnchor(),
        senderAvatarUrl = senderAvatarUrl?.takeIf { it.isNotBlank() },
        attachments = attachments.filter { it.id.isNotBlank() }.map { it.toDomainAttachment() },
    )
}

private fun AttachmentCommentReactionDto.toThreadAttachmentCommentReaction(): ThreadAttachmentCommentReaction =
    ThreadAttachmentCommentReaction(
        emoji = emoji,
        reactorType = reactorType,
        reactorId = reactorId
    )

private fun AttachmentCommentViewerDto.toThreadAttachmentCommentViewer(): ThreadAttachmentCommentViewer =
    ThreadAttachmentCommentViewer(canComment = canComment, reason = reason)

private fun AttachmentCommentAnchorDto.toThreadAttachmentCommentAnchor(): ThreadAttachmentCommentAnchor? {
    if (type != VideoTimestampAnchorType) return null
    val time = data?.get("time")?.jsonPrimitive?.takeUnless { it.isString }?.doubleOrNull ?: return null
    if (!time.isFinite() || time < 0.0) return null
    return ThreadAttachmentCommentAnchor.VideoTimestamp(time)
}

// web `anchorLabel` (attachmentCommentAnchors.ts): a section is `§ <heading>`, a line range
// `L<start>–<end>`; other anchors keep their own label or quote.
private fun AttachmentCommentAnchorDto.toAnchorLabel(): String? {
    toThreadAttachmentCommentAnchor()?.let { return it.label }
    val json = data ?: return null
    when (type) {
        "md-section" -> {
            val title =
                json["headingTitle"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: json["headingId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            if (title != null) return "§ $title".take(80)
        }
        "lines" -> {
            val start = json["start"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toLong()
            val end = json["end"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toLong() ?: start
            if (start != null) return if (end == null || end == start) "L$start" else "L$start–$end"
        }
    }
    val label =
        json["label"]?.jsonPrimitive?.contentOrNull
            ?: json["quote"]?.jsonPrimitive?.contentOrNull
            ?: json["text"]?.jsonPrimitive?.contentOrNull
    return label?.takeIf { it.isNotBlank() }?.take(80)
}

/**
 * One structured mention of `POST /messages` `mentions[]` (botiverse/slock `routes/messages.ts`
 * `parseStructuredMentions` / `messageService.StructuredMentionInput`): `type` user | agent | external,
 * `id` the actor's UUID (`external`: the `external_actor_projections.id` of a Slack participant), `name`
 * the handle as typed after `@`. Web sends the same `{ type, id, name }` (`MessageInput.tsx`).
 */
@Serializable
data class ThreadSendMessageMention(
    val type: String,
    val id: String,
    val name: String,
)

// slock #19169 / #19290 packages/server/src/routes/messages.ts. Ordinary sends omit these maps entirely.
@Serializable
internal data class StickerMessageBody(
    val channelId: String,
    val content: String,
    val randomId: String,
    val attachmentIds: List<String>,
    val attachmentPresentations: Map<String, String>,
)

@Serializable
internal data class StickerMessageBodyWithRef(
    val channelId: String,
    val content: String,
    val randomId: String,
    val attachmentIds: List<String>,
    val attachmentPresentations: Map<String, String>,
    val attachmentStickers: Map<String, StickerRef>,
)

@Serializable
data class ThreadSendMessageRequestBody(
    val channelId: String,
    val content: String,
    val attachmentIds: List<String> = emptyList(),
    val asTask: Boolean = false,
    val randomId: String? = null,
    val mentions: List<ThreadSendMessageMention> = emptyList(),
)

@Serializable
private data class ThreadSendMessageRequestBodyWithoutRandomId(
    val channelId: String,
    val content: String,
    val attachmentIds: List<String> = emptyList(),
    val asTask: Boolean = false
)

@Serializable
private data class ThreadSendMessageRequestBodyWithRandomId(
    val channelId: String,
    val content: String,
    val attachmentIds: List<String> = emptyList(),
    val asTask: Boolean = false,
    val randomId: String
)

/**
 * A send with structured mentions; the body without them stays byte-identical to before. Two shapes,
 * as for the plain send: slock `parseRandomId` accepts `randomId` missing or a non-empty string only,
 * and [threadApiJson] would write a null as `"randomId": null` (a 400 for the whole message).
 */
@Serializable
private data class ThreadSendMessageRequestBodyWithMentions(
    val channelId: String,
    val content: String,
    val attachmentIds: List<String> = emptyList(),
    val asTask: Boolean = false,
    val randomId: String,
    val mentions: List<ThreadSendMessageMention>,
)

@Serializable
private data class ThreadSendMessageRequestBodyWithMentionsWithoutRandomId(
    val channelId: String,
    val content: String,
    val attachmentIds: List<String> = emptyList(),
    val asTask: Boolean = false,
    val mentions: List<ThreadSendMessageMention>,
)

@Serializable
private data class PendingMentionActionExecuteRequestBody(
    val action: String,
    val resolutionIds: List<String>
)

/**
 * Every human send: `POST /api/v2/messages` (botiverse/slock `app.ts` mounts `messageV2Router`;
 * `routes/messages.ts` `createHumanMessage(…, "v2")`), the endpoint web `messageStore.sendMessage`
 * posts to. Same request body as v1 `POST /api/messages`; the response always wraps the message and
 * adds the sender-only `unresolvedMentionHandles`. Web has no v1 fallback, so neither has the app.
 */
@RaftCoreInternalApi const val SendMessagePath = "v2/messages"

/**
 * `unresolvedMentionHandles` of a send response, as web `normalizeSendMessageResponse` reads it:
 * the string items of an array (anything else is dropped), here also without blanks.
 */
@RaftCoreInternalApi fun JsonElement?.sendUnresolvedMentionHandles(): List<String> =
    (this as? kotlinx.serialization.json.JsonArray)
        ?.mapNotNull { item ->
            (item as? kotlinx.serialization.json.JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.takeIf { it.isNotBlank() }
        }
        .orEmpty()

/**
 * `deliveryWarnings` of a send response, as web `normalizeDeliveryWarnings` reads it (slock #19639):
 * keeps only agent warnings with a known `reason` and non-blank `targetId`, and literal `true` for
 * `outputUnreported`. Any unknown or malformed item is ignored so it can never fail a send.
 */
@RaftCoreInternalApi fun JsonElement?.sendDeliveryWarnings(): List<RaftMessageDeliveryWarning> =
    (this as? kotlinx.serialization.json.JsonArray)
        ?.mapNotNull { item ->
            val obj = item as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            val targetType = (obj["targetType"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            if (targetType != "agent") return@mapNotNull null
            val reasonWire = (obj["reason"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            val reason = RaftMessageDeliveryWarningReason.fromWire(reasonWire) ?: return@mapNotNull null
            val targetId =
                (obj["targetId"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                    ?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
            val outputUnreported =
                (obj["outputUnreported"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.takeIf { !it.isString }
                    ?.content == "true"
            RaftMessageDeliveryWarning(
                targetType = targetType,
                targetId = targetId,
                reason = reason,
                outputUnreported = outputUnreported,
            )
        }
        .orEmpty()

@RaftCoreInternalApi fun buildSharedThreadSendMessageBody(
    channelId: String,
    body: String,
    attachmentIds: List<String> = emptyList(),
    asTask: Boolean = false,
    randomId: String? = null
): String =
    buildSharedThreadSendMessageBody(
        ThreadSendMessageRequestBody(
            channelId = channelId,
            content = body,
            attachmentIds = attachmentIds,
            asTask = asTask,
            randomId = randomId?.takeIf { it.isNotBlank() }
        )
    )

fun buildSharedThreadSendMessageBody(request: ThreadSendMessageRequestBody): String {
    val randomId = request.randomId?.takeIf { it.isNotBlank() }
    if (request.mentions.isNotEmpty()) {
        return if (randomId == null) {
            threadApiJson.encodeToString(
                ThreadSendMessageRequestBodyWithMentionsWithoutRandomId(
                    channelId = request.channelId,
                    content = request.content,
                    attachmentIds = request.attachmentIds,
                    asTask = request.asTask,
                    mentions = request.mentions,
                )
            )
        } else {
            threadApiJson.encodeToString(
                ThreadSendMessageRequestBodyWithMentions(
                    channelId = request.channelId,
                    content = request.content,
                    attachmentIds = request.attachmentIds,
                    asTask = request.asTask,
                    randomId = randomId,
                    mentions = request.mentions,
                )
            )
        }
    }
    return if (randomId == null) {
        threadApiJson.encodeToString(
            ThreadSendMessageRequestBodyWithoutRandomId(
                channelId = request.channelId,
                content = request.content,
                attachmentIds = request.attachmentIds,
                asTask = request.asTask
            )
        )
    } else {
        threadApiJson.encodeToString(
            ThreadSendMessageRequestBodyWithRandomId(
                channelId = request.channelId,
                content = request.content,
                attachmentIds = request.attachmentIds,
                asTask = request.asTask,
                randomId = randomId
            )
        )
    }
}

@RaftCoreInternalApi fun buildPendingMentionActionExecuteBody(action: String, resolutionIds: List<String>): String =
    threadApiJson.encodeToString(
        PendingMentionActionExecuteRequestBody(
            action = action.canonicalPendingMentionActionVerb(),
            resolutionIds = resolutionIds
        )
    )

@RaftCoreInternalApi fun String.canonicalPendingMentionActionVerb(): String =
    when (trim()) {
        "invite" -> "add"
        else -> trim()
    }

@RaftCoreInternalApi fun buildSharedCreateOrOpenThreadBody(parentMessageId: String): String =
    threadApiJson.encodeToString(ParentMessageThreadRequestBody(parentMessageId))

private fun PendingMentionActionDto.toDomain(): PendingMentionAction? {
    val resolvedId = resolutionId?.takeIf { it.isNotBlank() } ?: id?.takeIf { it.isNotBlank() } ?: return null
    return PendingMentionAction(
        resolutionId = resolvedId,
        messageId = messageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        channelId = channelId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
        channelName = channelName?.takeIf { it.isNotBlank() },
        targetType = targetType?.takeIf { it.isNotBlank() } ?: "unknown",
        targetHandle = targetHandle.orEmpty(),
        targetAvatarUrl = targetAvatarUrl.normalizedPendingMentionAvatarUrl(),
        reason = reason.orEmpty(),
        availableActions = availableActions.map { it.trim() }.filter { it.isNotBlank() },
        expiresAt = expiresAt?.takeIf { it.isNotBlank() }
    )
}

@RaftCoreInternalApi fun String?.normalizedPendingMentionAvatarUrl(): String? =
    this?.trim()?.takeIf { it.isNotBlank() }

private fun PendingMentionActionExecuteResultDto.toDomain(): PendingMentionActionExecuteResult =
    PendingMentionActionExecuteResult(
        resolutionId = resolutionId,
        status = status,
        reason = reason
    )

/** The production parse dispatcher keeps its platform label; an injected one (tests) names itself. */
private fun CoroutineDispatcher.parseDispatcherLabel(): String =
    if (this === RaftJsonParseDispatcher) RAFT_JSON_PARSE_DISPATCHER_LABEL else toString()
