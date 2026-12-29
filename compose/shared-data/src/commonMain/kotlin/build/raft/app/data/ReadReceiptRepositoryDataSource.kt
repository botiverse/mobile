package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val readReceiptRepositoryJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private suspend fun RaftNetworkClient.channelUnreadCounts(
    priority: DataRequestPriority,
    serverId: ServerId
): HomeNetworkResponse =
    request(priority, "channels/unread", query = CHANNEL_UNREAD_SUMMARY_QUERY, serverIdOverride = serverId)

private suspend fun RaftNetworkClient.markChannelReadToSeq(
    priority: DataRequestPriority,
    channelId: ChannelId,
    bodyText: String,
    serverId: ServerId? = null
): HomeNetworkResponse =
    retryingReadMutationBusy {
        requestIdempotent(
            priority = priority,
            path = "channels/${channelId.value}/read",
            method = "POST",
            serverIdOverride = serverId,
            bodyText = bodyText
        )
    }

private suspend fun RaftNetworkClient.markChannelReadAll(
    priority: DataRequestPriority,
    channelId: ChannelId,
    serverId: ServerId? = null
): HomeNetworkResponse =
    retryingReadMutationBusy {
        requestIdempotent(
            priority = priority,
            path = "channels/${channelId.value}/read-all",
            method = "POST",
            serverIdOverride = serverId
        )
    }

/**
 * Sidebar "Mark All as Read" (slock `packages/server/src/routes/channels.ts`
 * `POST /:id/conversation-read-all`): reads the channel and its
 * active followed threads at one frontier. No request body. The response
 * `{ ok, serverId, markedCount, scopes: [{ scopeId, maxReadSeq, readStateVersion }] }` is the same
 * read-ack envelope [parseReadReceiptResult] reads for `inbox/read-all`.
 */
@RaftCoreInternalApi fun conversationReadAllPath(channelId: ChannelId): String =
    "channels/${channelId.value}/conversation-read-all"

private suspend fun RaftNetworkClient.markConversationReadAll(
    priority: DataRequestPriority,
    channelId: ChannelId,
    serverId: ServerId
): HomeNetworkResponse =
    retryingReadMutationBusy {
        requestIdempotent(
            priority = priority,
            path = conversationReadAllPath(channelId),
            method = "POST",
            serverIdOverride = serverId
        )
    }

private suspend fun RaftNetworkClient.markChannelUnread(
    priority: DataRequestPriority,
    channelId: ChannelId,
    serverId: ServerId? = null,
): HomeNetworkResponse =
    retryingReadMutationBusy {
        requestIdempotent(priority = priority, path = "channels/${channelId.value}/unread", method = "POST", serverIdOverride = serverId)
    }

private suspend fun RaftNetworkClient.markInboxReadAll(
    priority: DataRequestPriority,
    serverId: ServerId,
    clientRequestId: String? = null,
): HomeNetworkResponse {
    val cleanRequestId = clientRequestId?.takeIf(::isValidActivityClientRequestId)
    return retryingReadMutationBusy {
        requestIdempotent(
            priority = priority,
            path = "channels/inbox/read-all",
            method = "POST",
            serverIdOverride = serverId,
            headers = cleanRequestId?.let { mapOf(ActivityClientRequestIdHeader to it) } ?: emptyMap(),
        )
    }
}

class RealReadReceiptRepository(
    private val sessionStore: RaftAuthSessionStore,
    private val networkClient: RaftNetworkClient,
    private val logger: (String) -> Unit = {},
    private val warningLogger: (String) -> Unit = {}
) : ReadReceiptRepository {
    override suspend fun getUnreadCounts(serverId: ServerId): DataResult<ChannelUnreadSnapshot> {
        val context = serverContext(serverId) ?: return authRequired()
        return executeReadReceipt(
            emptyReason = EmptyReason.NoInboxItems,
            block = { networkClient.channelUnreadCounts(DataRequestPriority.Visible, serverId) },
            source = "read_unread_counts",
            mapper = { bodyText, _ ->
                parseChannelUnreadSnapshot(bodyText, context.server)
                    ?: throw IllegalStateException("Unread summary response missing channels/threadUnread")
            }
        )
    }

    /** A fresh read state per scope, or null when none can be had now (offline, overloaded, remembered). */
    @RaftCoreInternalApi suspend fun loadFreshReadFrontiers(serverId: ServerId): Map<ChannelId, ReadReceiptFrontier>? {
        serverContext(serverId) ?: return null
        val response =
            try {
                networkClient.channelUnreadCounts(DataRequestPriority.Background, serverId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                return null
            }
        if (!response.isSuccessful || response.raftStaleReason() != null) return null
        return response.bodyText?.let(::parseFreshReadFrontiers)
    }

    override suspend fun markChannelReadToSeq(
        channelId: ChannelId,
        seq: Long
    ): DataResult<ReadReceiptResult> {
        val context = currentContext() ?: return authRequired()
        return markChannelReadToSeq(context.server.id, channelId, seq)
    }

    @RaftCoreInternalApi suspend fun markChannelReadToSeq(
        serverId: ServerId,
        channelId: ChannelId,
        seq: Long
    ): DataResult<ReadReceiptResult> {
        serverContext(serverId) ?: return authRequired()
        if (seq <= 0L) return DataResult.Empty(EmptyReason.NoMessages)
        return executeReadReceipt(
            emptyReason = EmptyReason.NoMessages,
            sentAsServerId = serverId,
            block = {
                networkClient.markChannelReadToSeq(
                    DataRequestPriority.Visible,
                    channelId,
                    buildSharedReadSeqBody(seq),
                    serverId
                )
            },
            source = "read_channel_seq",
            mapper = { bodyText, response ->
                parseReadReceiptResult(
                    bodyText,
                    fallbackChannelId = channelId,
                    fallbackSeq = seq
                )?.copy(readSeq = response.raftReadSeq())
                    ?: throw IllegalStateException("Read receipt response missing ok")
            }
        )
    }

    override suspend fun markChannelReadAll(channelId: ChannelId): DataResult<ReadReceiptResult> {
        val context = currentContext() ?: return authRequired()
        return markChannelReadAll(context.server.id, channelId)
    }

    override suspend fun markChannelReadAll(
        serverId: ServerId,
        channelId: ChannelId
    ): DataResult<ReadReceiptResult> {
        serverContext(serverId) ?: return authRequired()
        return executeReadReceipt(
            emptyReason = EmptyReason.NoMessages,
            sentAsServerId = serverId,
            block = { networkClient.markChannelReadAll(DataRequestPriority.Visible, channelId, serverId) },
            source = "read_channel_all",
            mapper = { bodyText, response ->
                parseReadReceiptResult(bodyText, fallbackChannelId = channelId)
                    ?.copy(readSeq = response.raftReadSeq())
                    ?: throw IllegalStateException("Read receipt response missing ok")
            }
        )
    }

    /**
     * Sidebar "Mark All as Read" for [channelId] and its followed threads. A user-blocking menu
     * mutation, so it runs at [DataRequestPriority.Foreground]. Each acknowledged scope comes back in
     * [ReadReceiptResult.scopes].
     */
    suspend fun markConversationReadAll(channelId: ChannelId): DataResult<ReadReceiptResult> {
        val context = currentContext() ?: return authRequired()
        return executeReadReceipt(
            emptyReason = EmptyReason.NoMessages,
            sentAsServerId = context.server.id,
            block = {
                networkClient.markConversationReadAll(DataRequestPriority.Foreground, channelId, context.server.id)
            },
            source = "read_conversation_all",
            mapper = { bodyText, response ->
                parseReadReceiptResult(bodyText, fallbackChannelId = channelId)
                    ?.copy(readSeq = response.raftReadSeq())
                    ?: throw IllegalStateException("Conversation read-all response missing ok")
            }
        )
    }

    override suspend fun markChannelUnread(channelId: ChannelId): DataResult<ReadReceiptResult> {
        currentContext() ?: return authRequired()
        return sendChannelUnread(channelId, serverId = null)
    }

    override suspend fun markChannelUnread(serverId: ServerId, channelId: ChannelId): DataResult<ReadReceiptResult> {
        serverContext(serverId) ?: return authRequired()
        return sendChannelUnread(channelId, serverId)
    }

    private suspend fun sendChannelUnread(channelId: ChannelId, serverId: ServerId?): DataResult<ReadReceiptResult> =
        executeReadReceipt(
            emptyReason = EmptyReason.NoMessages,
            sentAsServerId = serverId,
            sentAsSelectedServer = serverId == null,
            block = { networkClient.markChannelUnread(DataRequestPriority.Visible, channelId, serverId) },
            source = "read_channel_unread",
            mapper = { bodyText, _ ->
                parseMarkConversationUnreadResult(bodyText, channelId)
                    ?: throw IllegalStateException("Unread response does not match MarkConversationUnreadResponse")
            }
        )

    override suspend fun markInboxReadAll(serverId: ServerId): DataResult<ReadReceiptResult> =
        markInboxReadAll(serverId, clientRequestId = null)

    override suspend fun markInboxReadAll(
        serverId: ServerId,
        clientRequestId: String?,
    ): DataResult<ReadReceiptResult> {
        serverContext(serverId) ?: return authRequired()
        return executeReadReceipt(
            emptyReason = EmptyReason.NoInboxItems,
            sentAsServerId = serverId,
            block = { networkClient.markInboxReadAll(DataRequestPriority.Visible, serverId, clientRequestId) },
            source = "read_inbox_all",
            mapper = { bodyText, response ->
                parseInboxReadAllResult(bodyText, statusCode = response.code)
                    ?.copy(
                        readSeq = response.raftReadSeq(),
                        readAllPosition = response.raftReadAllPosition(),
                    )
                    ?: throw IllegalStateException("Inbox read-all response missing ok or pending receipt")
            }
        )
    }

    override suspend fun checkReadMutationTerminal(
        serverId: ServerId,
        mutationId: String,
        authoritySeq: Long,
    ): Boolean? = checkReadMutationFrontier(serverId, mutationId, authoritySeq)?.terminal

    override suspend fun checkReadMutationFrontier(
        serverId: ServerId,
        mutationId: String,
        authoritySeq: Long,
    ): ReadMutationFrontierResult? {
        serverContext(serverId) ?: return null
        val cleanMutationId = mutationId.trim().takeIf { it.isNotEmpty() } ?: return null
        val response =
            try {
                networkClient.request(
                    priority = DataRequestPriority.Background,
                    path = "read-mutations/frontier",
                    method = "GET",
                    query = listOf("mutationId" to cleanMutationId),
                    serverIdOverride = serverId,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                return null
            }
        if (!response.isSuccessful) return null
        val body = response.bodyText?.takeIf { it.isNotBlank() } ?: return null
        val terminal = parseReadMutationFrontierTerminal(body, cleanMutationId, authoritySeq) ?: return null
        return ReadMutationFrontierResult(
            terminal = terminal,
            readAllPosition = if (terminal) response.raftReadAllPosition() else null,
        )
    }

    private suspend fun serverContext(serverId: ServerId): ReadReceiptServerContext? {
        val session = sessionStore.readSession() ?: return null
        val requestedId = serverId.value.trim().takeIf { it.isNotBlank() } ?: return null
        val server = session.servers.firstOrNull { it.id == requestedId }?.toServerSummary() ?: return null
        return ReadReceiptServerContext(server)
    }

    private suspend fun currentContext(): ReadReceiptServerContext? {
        val session = sessionStore.readSession() ?: return null
        val selectedId = session.currentServerId ?: return null
        return serverContext(ServerId(selectedId))
    }

    /**
     * A read write ([sentAsServerId] set, or [sentAsSelectedServer] for a request that names no
     * server) captures who it is first sent as; a `429 read_mutation_busy` resend after the account
     * (or that server) changed is not sent (slock #18915). Reads pass neither.
     */
    private suspend fun <T> executeReadReceipt(
        emptyReason: EmptyReason,
        block: suspend () -> HomeNetworkResponse,
        source: String,
        mapper: (String, HomeNetworkResponse) -> T,
        sentAsServerId: ServerId? = null,
        sentAsSelectedServer: Boolean = false,
    ): DataResult<T> {
        var statusCode: Int? = null
        return try {
            val response =
                if (sentAsServerId != null || sentAsSelectedServer) {
                    withReadMutationSenderGuard(
                        serverId = sentAsServerId?.value,
                        readSession = sessionStore::readSession,
                        block = block,
                    )
                } else {
                    block()
                }
            statusCode = response.code
            if (!response.isSuccessful) return response.toReadReceiptDataError()
            val body = response.bodyText.orEmpty()
            if (body.isBlank()) return DataResult.Empty(emptyReason)
            DataResult.Content(
                parseResponseBodyWithTrace(
                    source = source,
                    markerPrefix = "read_receipt",
                    body = body,
                    code = response.code,
                    hasBody = response.bodyText != null,
                    diagnosticsLogger = logger,
                    parser = { mapper(body, response) }
                )
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: Exception) {
            warningLogger(
                "parse_failed source=$source stage=response_or_mapper status=${statusCode ?: "unknown"} exception=${exception::class.simpleName}"
            )
            DataResult.Error(ScreenError(code = "network_parse_failed", retryable = true))
        }
    }
}

/**
 * Auth view used by a process read-receipt owner.
 *
 * The network middleware re-reads this store immediately before signing HTTP, so an account
 * switch between coordinator validation and transport fails closed instead of borrowing the new
 * account's token for an old owner. The selected server is similarly fixed to the owner bucket.
 */
@RaftCoreInternalApi class ReadReceiptOwnerAuthSessionStore(
    private val delegate: RaftAuthSessionStore,
    private val owner: ReadReceiptOwner
) : RaftAuthSessionStore by delegate {
    override suspend fun readSession(): StoredAuthSession? {
        val session = delegate.readSession() ?: return null
        if (session.user.id != owner.accountId) return null
        val server = session.servers.firstOrNull { it.id == owner.serverId } ?: return null
        return session.copy(
            selectedServerId = server.id,
            selectedServerSlug = server.slug,
            allowImplicitServerFallback = false
        )
    }

    override suspend fun saveSession(session: StoredAuthSession) = Unit

    override suspend fun replaceAuthenticatedSession(session: StoredAuthSession) = Unit

    override suspend fun replaceAuthenticatedSessionPreservingSelection(session: StoredAuthSession) = Unit

    override suspend fun updateTokens(accessToken: String, refreshToken: String) {
        val current = readSession() ?: return
        delegate.rotateTokensIfMatch(
            expectedAccessToken = current.accessToken,
            expectedRefreshToken = current.refreshToken,
            newAccessToken = accessToken,
            newRefreshToken = refreshToken
        )
    }

    override suspend fun rotateTokensIfMatch(
        expectedAccessToken: String,
        expectedRefreshToken: String,
        newAccessToken: String,
        newRefreshToken: String
    ): StoredAuthSession? {
        if (readSession() == null) return null
        return delegate.rotateTokensIfMatch(
            expectedAccessToken = expectedAccessToken,
            expectedRefreshToken = expectedRefreshToken,
            newAccessToken = newAccessToken,
            newRefreshToken = newRefreshToken
        )?.takeIf { it.user.id == owner.accountId && it.servers.any { server -> server.id == owner.serverId } }
    }

    override suspend fun updateMetadata(
        expectedAccountId: String?,
        transform: (StoredAuthSession) -> StoredAuthSession
    ) = Unit

    override suspend fun updateSelectedServer(serverId: String?, serverSlug: String?) = Unit

    override suspend fun clearSession(reason: String, source: String) {
        val current = readSession() ?: return
        delegate.clearSessionIfMatches(
            expectedAccountId = owner.accountId,
            expectedAccessToken = current.accessToken,
            expectedRefreshToken = current.refreshToken,
            reason = reason,
            source = source
        )
    }

    override suspend fun clearSessionIfMatches(
        expectedAccountId: String,
        expectedAccessToken: String,
        expectedRefreshToken: String,
        reason: String,
        source: String
    ): Boolean {
        if (expectedAccountId != owner.accountId || readSession() == null) return false
        return delegate.clearSessionIfMatches(
            expectedAccountId = expectedAccountId,
            expectedAccessToken = expectedAccessToken,
            expectedRefreshToken = expectedRefreshToken,
            reason = reason,
            source = source
        )
    }

    override suspend fun clearSessionIfMatchesOutcome(
        expectedAccountId: String,
        expectedAccessToken: String,
        expectedRefreshToken: String,
        reason: String,
        source: String,
    ): AuthSessionClearOutcome {
        if (expectedAccountId != owner.accountId) return AuthSessionClearOutcome.AuthorityChanged
        return delegate.clearSessionIfMatchesOutcome(
            expectedAccountId = expectedAccountId,
            expectedAccessToken = expectedAccessToken,
            expectedRefreshToken = expectedRefreshToken,
            reason = reason,
            source = source,
        )
    }
}

private data class ReadReceiptServerContext(val server: ServerSummary)

@Serializable
data class ReadSeqRequestBody(val seq: Long)

fun buildSharedReadSeqBody(seq: Long): String =
    readReceiptRepositoryJson.encodeToString(ReadSeqRequestBody(seq))

private fun authRequired(): DataResult.NoPermission =
    authSessionRequiredResult()

private fun authRequired(serverMessage: String?): DataResult.NoPermission =
    authSessionRequiredResult(serverMessage)

private fun <T> HomeNetworkResponse.toReadReceiptDataError(): DataResult<T> {
    val serverMessage = readReceiptRouteErrorTextOrNull()
    return when (code) {
        401 -> authRequired(serverMessage)
        403 ->
            DataResult.NoPermission(
                PermissionBlocker(
                    code = "server_forbidden",
                    requiredCapability = "server_access",
                    serverMessage = serverMessage
                )
            )
        in 500..599 ->
            DataResult.Error(ScreenError(code = "server_unavailable", retryable = true, serverMessage = serverMessage))
        else ->
            DataResult.Error(ScreenError(code = "http_$code", retryable = code != 404, serverMessage = serverMessage))
    }
}

@Serializable
private data class ReadReceiptRouteErrorDto(val error: String? = null)

private fun HomeNetworkResponse.readReceiptRouteErrorTextOrNull(): String? {
    val payload = bodyText?.takeIf { it.isNotBlank() }
        ?: errorBodyText?.takeIf { it.isNotBlank() }
        ?: return null
    return runCatching {
        readReceiptRepositoryJson.decodeFromString(ReadReceiptRouteErrorDto.serializer(), payload)
            .error
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
