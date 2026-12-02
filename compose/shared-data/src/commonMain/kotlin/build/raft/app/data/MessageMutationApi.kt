package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ServerId
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/*
 * Message edit & delete: the ONE adapter between the app and the server's author mutation routes
 * (`#proj-mobile:#523`, Architecture #46, flag `message_edit_delete_v0`). Everything that knows a
 * route, a field name or a refusal code lives in this file, so aligning with the merged server is a
 * small diff here.
 *
 * Contract source: botiverse/slock staging at 9b413f531a06 (the merge of #17863, final head
 * 522a566eb6eb; #17879 merged as 1f53e89c3b52, migration 0870: the `message_mutation_states` /
 * `message_revisions` tables) —
 * `packages/server/src/routes/messageMutations.ts` + `services/messageMutationService.ts`:
 *
 * - `GET /api/messages/:id/edit` → 200 `{ content, bodyRevision, mutableUntil }` (`beginMessageEdit`,
 *   `Cache-Control: no-store`): the current text and version, read from one snapshot. An edit always
 *   starts here: the version lives in `message_mutation_states`, so message lists don't carry it and
 *   only the `message:updated` echo of an author edit or delete does, as a decimal string
 *   (`withBodyRevision`); other `message:updated` sources omit it.
 * - `PATCH /api/messages/:id` `{ content, expectedRevision, requestId }` → 200
 *   `{ messageId, bodyRevision, editedAt, readBefore: { agents }, mutationWindowMs }`.
 *   `bodyRevision` and `expectedRevision` are bigint text ("2"); a number is accepted too.
 * - `DELETE /api/messages/:id` → 200 `{ messageId, deletedAt, deletedBy: "author" | "owner",
 *   readBefore?: { agents }, mutationWindowMs }`.
 * - Errors are `{ code, error }`: 404 `message_not_found` (also: not the author, flag off),
 *   403 `assistant_mutation_forbidden`, 403 `channel_read_only` (GET and PATCH),
 *   400 `invalid_request`, 409 `message_deleted`, 409 `idempotency_conflict`,
 *   409 `message_revision_conflict` (+ `bodyRevision`, `content` of the current version),
 *   409 `message_mutation_window_expired`, 409 `edit_limit_reached`, 429 `rate_limited`
 *   (`Retry-After`), and 409 `edit_unavailable`: GET and PATCH for a message v0 cannot edit — a
 *   card or non-chat message, one an assistant sent for its owner (`delegated_by_agent_id`), or one
 *   on a pilot encrypted server (stored ciphertext / configured shadow owner). DELETE returns it only
 *   for a card or non-chat message (`authorize`); assistant-sent and encrypted messages delete as usual.
 * - Hide for me (Architecture §4b, a separate server PR): route not published. [MESSAGE_HIDE_FOR_ME_ROUTE_READY]
 *   keeps the client from offering it until it is.
 */

/** The hide-for-me routes exist on the server (Architecture §4b). False until that PR merges. */
const val MESSAGE_HIDE_FOR_ME_ROUTE_READY: Boolean = false

/** Server `MAX_EDITS_PER_MESSAGE` (messageMutationService.ts): a message is edited at most this many times. */
const val MESSAGE_EDIT_MAX_EDITS: Int = 10

private val messageMutationJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

@Serializable
private data class WireMessageEditRequest(
    val content: String,
    val expectedRevision: String,
    val requestId: String,
)

@Serializable
private data class WireReadBefore(val agents: Int? = null)

@Serializable
private data class WireMessageEditResponse(
    val messageId: String? = null,
    val bodyRevision: JsonElement? = null,
    val editedAt: String? = null,
    val readBefore: WireReadBefore? = null,
    val mutationWindowMs: Long? = null,
)

@Serializable
private data class WireMessageDeleteResponse(
    val messageId: String? = null,
    val deletedAt: String? = null,
    val deletedBy: String? = null,
    val readBefore: WireReadBefore? = null,
    val mutationWindowMs: Long? = null,
)

/** `beginMessageEdit`'s answer: `{ content, bodyRevision, mutableUntil }`. */
@Serializable
private data class WireMessageEditSource(
    val content: String? = null,
    val bodyRevision: JsonElement? = null,
    val mutableUntil: String? = null,
)

/** A wire `bodyRevision` (bigint text, or a number) as a positive revision; null otherwise. */
fun parseMessageBodyRevision(element: JsonElement?): Long? {
    val primitive = element as? JsonPrimitive ?: return null
    val value = if (primitive.isString) primitive.content.trim().toLongOrNull() else primitive.longOrNull
    return value?.takeIf { it > 0 }
}

/** The current text and version an edit starts from (`GET /api/messages/:id/edit`). */
data class MessageEditSource(
    val content: String,
    val bodyRevision: Long,
    /** The end of the author's window by the server's clock (ISO); null when not sent. */
    val mutableUntil: String? = null,
)

/** Why the server refused or failed one edit or delete. */
sealed interface MessageMutationRefusal {
    /** 409 `message_mutation_window_expired`: past the window, by the server's clock. */
    data object WindowExpired : MessageMutationRefusal

    /** 409 `message_revision_conflict`: changed on another device; the current version. */
    data class RevisionConflict(val currentRevision: Long, val currentContent: String) : MessageMutationRefusal

    /** 409 `edit_limit_reached`: edited [MESSAGE_EDIT_MAX_EDITS] times already. */
    data object EditLimitReached : MessageMutationRefusal

    /** 429 `rate_limited`: editing too fast; [retryAfterSeconds] from `Retry-After`. */
    data class RateLimited(val retryAfterSeconds: Int) : MessageMutationRefusal

    /** 403 `channel_read_only`: the person can no longer post here (edit only). */
    data object ChannelReadOnly : MessageMutationRefusal

    /** 409 `message_deleted`: deleted already (another device). */
    data object AlreadyDeleted : MessageMutationRefusal

    /** 409 `edit_unavailable`: a message v0 cannot edit (card, sent by an assistant for its owner, pilot encrypted server). */
    data object EditUnavailable : MessageMutationRefusal

    /** 404 `message_not_found`: gone, no longer visible, or the feature is off on the server. */
    data object NotFound : MessageMutationRefusal

    /** Anything else (offline, 5xx, `invalid_request`, `idempotency_conflict`, `assistant_mutation_forbidden`). */
    data class Failed(val error: ScreenError) : MessageMutationRefusal
}

sealed interface MessageEditSourceResult {
    data class Ready(val source: MessageEditSource) : MessageEditSourceResult
    data class Refused(val refusal: MessageMutationRefusal) : MessageEditSourceResult
}

sealed interface MessageEditResult {
    /** Saved as [bodyRevision]; [readByAgents] agents had read the earlier text. */
    data class Saved(val bodyRevision: Long?, val editedAt: String?, val readByAgents: Int) : MessageEditResult
    data class Refused(val refusal: MessageMutationRefusal) : MessageEditResult
}

sealed interface MessageDeleteResult {
    /** Deleted for everyone; [readByAgents] agents had read it (null when the server didn't say). */
    data class Deleted(val deletedAt: String?, val deletedBy: String?, val readByAgents: Int?) : MessageDeleteResult
    data class Refused(val refusal: MessageMutationRefusal) : MessageDeleteResult
}

sealed interface MessageHideResult {
    data object Done : MessageHideResult
    data class Refused(val refusal: MessageMutationRefusal) : MessageHideResult
}

interface RaftMessageMutationApi {
    suspend fun editSource(serverId: ServerId, messageId: String): MessageEditSourceResult

    suspend fun edit(
        serverId: ServerId,
        messageId: String,
        content: String,
        expectedRevision: Long,
        requestId: String,
    ): MessageEditResult

    suspend fun deleteForEveryone(serverId: ServerId, messageId: String): MessageDeleteResult

    suspend fun hideForMe(serverId: ServerId, messageId: String): MessageHideResult

    suspend fun unhideForMe(serverId: ServerId, messageId: String): MessageHideResult
}

private fun messageMutationErrorBody(bodyText: String?): JsonObject? =
    bodyText?.takeIf(String::isNotBlank)?.let { text ->
        runCatching { messageMutationJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
    }

private fun JsonObject.stringField(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

/** The refusal an error answer [code] / [bodyText] means. */
@RaftCoreInternalApi fun messageMutationRefusalOf(
    code: Int,
    bodyText: String?,
    traceId: String?,
    retryAfterHeader: String? = null,
): MessageMutationRefusal {
    val body = messageMutationErrorBody(bodyText)
    val errorCode = body?.stringField("code")?.trim()?.takeIf(String::isNotEmpty)
    // The server's own sentence (`{ code, error }`), shown under the localized line with the trace ID.
    val serverMessage = body?.stringField("error")?.trim()?.takeIf(String::isNotEmpty)
    return when (errorCode) {
        "message_mutation_window_expired" -> MessageMutationRefusal.WindowExpired
        "message_revision_conflict" -> {
            val revision = parseMessageBodyRevision(body?.get("bodyRevision"))
            val content = body?.stringField("content")
            if (revision != null && content != null) {
                MessageMutationRefusal.RevisionConflict(revision, content)
            } else {
                MessageMutationRefusal.Failed(ScreenError(code = errorCode, serverMessage = serverMessage, traceId = traceId))
            }
        }
        "edit_limit_reached" -> MessageMutationRefusal.EditLimitReached
        "rate_limited" -> MessageMutationRefusal.RateLimited(parseRetryAfterSeconds(retryAfterHeader))
        "channel_read_only" -> MessageMutationRefusal.ChannelReadOnly
        "message_deleted" -> MessageMutationRefusal.AlreadyDeleted
        "edit_unavailable" -> MessageMutationRefusal.EditUnavailable
        "message_not_found" -> MessageMutationRefusal.NotFound
        else ->
            when {
                code == 429 -> MessageMutationRefusal.RateLimited(parseRetryAfterSeconds(retryAfterHeader))
                code == 404 && errorCode == null -> MessageMutationRefusal.NotFound
                // `invalid_request`, `idempotency_conflict`, `assistant_mutation_forbidden`, a 5xx, or
                // a code this build doesn't know: never silent, the server's text + trace ID.
                else ->
                    MessageMutationRefusal.Failed(
                        ScreenError(code = errorCode ?: "message_mutation_failed_$code", serverMessage = serverMessage, traceId = traceId)
                    )
            }
    }
}

/** `Retry-After` in seconds (the server sends `60`); 60 when absent or not a number. */
@RaftCoreInternalApi fun parseRetryAfterSeconds(header: String?): Int =
    header?.trim()?.toIntOrNull()?.takeIf { it in 1..3600 } ?: 60

@RaftCoreInternalApi fun messageEditSourceResultOf(code: Int, bodyText: String?, traceId: String?): MessageEditSourceResult {
    if (code !in 200..299) return MessageEditSourceResult.Refused(messageMutationRefusalOf(code, bodyText, traceId))
    val wire =
        bodyText?.let { text ->
            try {
                messageMutationJson.decodeFromString(WireMessageEditSource.serializer(), text)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    val content = wire?.content
    val revision = parseMessageBodyRevision(wire?.bodyRevision)
    if (content == null || revision == null) {
        return MessageEditSourceResult.Refused(
            MessageMutationRefusal.Failed(ScreenError(code = "message_edit_source_unreadable", traceId = traceId))
        )
    }
    return MessageEditSourceResult.Ready(
        MessageEditSource(
            content = content,
            bodyRevision = revision,
            mutableUntil = wire.mutableUntil?.takeIf(String::isNotBlank),
        )
    )
}

@RaftCoreInternalApi fun messageEditResultOf(
    code: Int,
    bodyText: String?,
    traceId: String?,
    retryAfterHeader: String? = null,
): MessageEditResult {
    if (code !in 200..299) return MessageEditResult.Refused(messageMutationRefusalOf(code, bodyText, traceId, retryAfterHeader))
    val wire =
        bodyText?.let { text ->
            runCatching { messageMutationJson.decodeFromString(WireMessageEditResponse.serializer(), text) }.getOrNull()
        }
    return MessageEditResult.Saved(
        bodyRevision = parseMessageBodyRevision(wire?.bodyRevision),
        editedAt = wire?.editedAt?.takeIf(String::isNotBlank),
        readByAgents = wire?.readBefore?.agents?.coerceAtLeast(0) ?: 0,
    )
}

@RaftCoreInternalApi fun messageDeleteResultOf(code: Int, bodyText: String?, traceId: String?): MessageDeleteResult {
    if (code !in 200..299) return MessageDeleteResult.Refused(messageMutationRefusalOf(code, bodyText, traceId))
    val wire =
        bodyText?.let { text ->
            runCatching { messageMutationJson.decodeFromString(WireMessageDeleteResponse.serializer(), text) }.getOrNull()
        }
    return MessageDeleteResult.Deleted(
        deletedAt = wire?.deletedAt?.takeIf(String::isNotBlank),
        deletedBy = wire?.deletedBy?.takeIf(String::isNotBlank),
        readByAgents = wire?.readBefore?.agents?.coerceAtLeast(0),
    )
}

@RaftCoreInternalApi fun messageHideResultOf(code: Int, bodyText: String?, traceId: String?): MessageHideResult =
    if (code in 200..299) MessageHideResult.Done else MessageHideResult.Refused(messageMutationRefusalOf(code, bodyText, traceId))

/** The request body of one edit; [requestId] dedupes a retry of the same save on the server. */
@RaftCoreInternalApi fun messageEditRequestBody(content: String, expectedRevision: Long, requestId: String): String =
    messageMutationJson.encodeToString(
        WireMessageEditRequest.serializer(),
        WireMessageEditRequest(content = content, expectedRevision = expectedRevision.toString(), requestId = requestId),
    )

private fun HomeNetworkResponse.retryAfterHeader(): String? =
    responseHeaders.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }?.value?.firstOrNull()

@RaftCoreInternalApi class RaftMessageMutationNetworkApi(
    private val networkClient: RaftNetworkClient,
) : RaftMessageMutationApi {
    private fun networkFailure() = MessageMutationRefusal.Failed(ScreenError(code = "network", traceId = null))

    override suspend fun editSource(serverId: ServerId, messageId: String): MessageEditSourceResult {
        val response =
            runCatchingPreservingCancellation {
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = "messages/${encodeMessageMutationPathSegment(messageId)}/edit",
                    serverIdOverride = serverId,
                )
            }.getOrElse { return MessageEditSourceResult.Refused(networkFailure()) }
        return messageEditSourceResultOf(response.code, response.bodyText ?: response.errorBodyText, response.traceId)
    }

    override suspend fun edit(
        serverId: ServerId,
        messageId: String,
        content: String,
        expectedRevision: Long,
        requestId: String,
    ): MessageEditResult {
        val response =
            runCatchingPreservingCancellation {
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = "messages/${encodeMessageMutationPathSegment(messageId)}",
                    method = "PATCH",
                    serverIdOverride = serverId,
                    bodyText = messageEditRequestBody(content, expectedRevision, requestId),
                )
            }.getOrElse { return MessageEditResult.Refused(networkFailure()) }
        return messageEditResultOf(
            response.code,
            response.bodyText ?: response.errorBodyText,
            response.traceId,
            response.retryAfterHeader(),
        )
    }

    override suspend fun deleteForEveryone(serverId: ServerId, messageId: String): MessageDeleteResult {
        val response =
            runCatchingPreservingCancellation {
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = "messages/${encodeMessageMutationPathSegment(messageId)}",
                    method = "DELETE",
                    serverIdOverride = serverId,
                )
            }.getOrElse { return MessageDeleteResult.Refused(networkFailure()) }
        return messageDeleteResultOf(response.code, response.bodyText ?: response.errorBodyText, response.traceId)
    }

    override suspend fun hideForMe(serverId: ServerId, messageId: String): MessageHideResult =
        hideRequest(serverId, messageId, method = "PUT")

    override suspend fun unhideForMe(serverId: ServerId, messageId: String): MessageHideResult =
        hideRequest(serverId, messageId, method = "DELETE")

    // PENDING contract verification: the hide-for-me route is not published (Architecture §4b);
    // never called while [MESSAGE_HIDE_FOR_ME_ROUTE_READY] is false.
    private suspend fun hideRequest(serverId: ServerId, messageId: String, method: String): MessageHideResult {
        if (!MESSAGE_HIDE_FOR_ME_ROUTE_READY) {
            return MessageHideResult.Refused(MessageMutationRefusal.Failed(ScreenError(code = "hide_for_me_unavailable", traceId = null)))
        }
        val response =
            runCatchingPreservingCancellation {
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = "messages/${encodeMessageMutationPathSegment(messageId)}/hidden",
                    method = method,
                    serverIdOverride = serverId,
                )
            }.getOrElse { return MessageHideResult.Refused(networkFailure()) }
        return messageHideResultOf(response.code, response.bodyText ?: response.errorBodyText, response.traceId)
    }
}

/** A path segment as `encodeURIComponent` writes it (message ids are UUIDs). */
private fun encodeMessageMutationPathSegment(value: String): String =
    buildString {
        value.encodeToByteArray().forEach { byte ->
            val c = byte.toInt().toChar()
            if (c.isLetterOrDigit() && c.code < 128 || c in "-_.!~*'()") {
                append(c)
            } else {
                append('%')
                append(((byte.toInt() shr 4) and 0xF).toString(16).uppercase())
                append((byte.toInt() and 0xF).toString(16).uppercase())
            }
        }
    }
