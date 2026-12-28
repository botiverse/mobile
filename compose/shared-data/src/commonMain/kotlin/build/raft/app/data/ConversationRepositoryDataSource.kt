package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.projectionRejectingDiagnosticsLogger
import build.raft.app.strictProjectionDiagnosticsLogger
import build.raft.app.RaftTaskConversationChannelKind
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.normalizedThreadChannelKind
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationSummary
import build.raft.app.model.Message
import build.raft.app.model.MessageDeliveryState
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadConversation
import build.raft.app.model.ThreadId
import build.raft.app.model.conversationSafeDisplayTitleOrNull
import build.raft.app.model.headerIdentityIds
import build.raft.app.model.nameIsBlankOrIdentity
import build.raft.app.model.parentChannelIdOrNull
import build.raft.app.model.parentMessageIdOrNull
import build.raft.app.model.threadIdentity
import build.raft.app.model.topLevelThreadId
import build.raft.app.network.MultipartFile
import build.raft.app.network.sync.ThreadRepliesAuthoritativeSnapshot
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesScopeIdentity
import build.raft.app.model.TaskSummary
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.JsonElement
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private val conversationRepositoryJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@RaftCoreInternalApi interface AuthorityBoundAttachmentUploader {
    suspend fun uploadAttachmentsBound(
        request: AttachmentUploadRequest,
        expectedAuthority: RaftExpectedAuthBinding
    ): DataResult<AttachmentUploadResult>
}

@RaftCoreInternalApi class RealConversationAuthorityBoundAttachmentUploader(
    private val repository: RealConversationRepository
) : AuthorityBoundAttachmentUploader {
    override suspend fun uploadAttachmentsBound(
        request: AttachmentUploadRequest,
        expectedAuthority: RaftExpectedAuthBinding
    ): DataResult<AttachmentUploadResult> =
        repository.uploadAttachmentsBound(request, expectedAuthority)
}

@RaftCoreInternalApi fun interface ProgressiveConversationAttachmentUploader {
    suspend fun uploadAttachmentsWithProgress(
        request: AttachmentUploadRequest,
        onProgress: (build.raft.app.network.RaftWireTransferProgress) -> Unit
    ): DataResult<AttachmentUploadResult>
}

private fun DataResult<*>.conversationDiagnosticsResult(): String =
    when (this) {
        is DataResult.Content -> "content"
        is DataResult.Empty -> "empty:${reason.name}"
        is DataResult.Error -> "error:${error.code}"
        is DataResult.NoPermission -> "no_permission:${blocker.code}"
    }

private suspend fun RaftNetworkClient.channelMessages(
    priority: DataRequestPriority,
    channelId: ChannelId,
    limit: Int,
    beforeSeq: Long? = null,
    afterSeq: Long? = null,
    serverIdOverride: ServerId? = null,
): HomeNetworkResponse =
    request(
        priority = priority,
        path = "messages/channel/${channelId.value}",
        serverIdOverride = serverIdOverride,
        query =
            listOfNotNull(
                "limit" to limit.toString(),
                beforeSeq?.let { "before" to it.toString() },
                afterSeq?.let { "after" to it.toString() }
            )
    )

private suspend fun RaftNetworkClient.messageContext(
    priority: DataRequestPriority,
    messageId: MessageId,
    channelId: ChannelId? = null,
    serverIdOverride: ServerId? = null,
): HomeNetworkResponse =
    request(
        priority = priority,
        path = "messages/context/${messageId.value}",
        query = listOfNotNull(channelId?.let { "channelId" to it.value }),
        serverIdOverride = serverIdOverride,
    )

private suspend fun RaftNetworkClient.messageSync(
    priority: DataRequestPriority,
    sinceSeq: Long,
    limit: Int,
    channelId: ChannelId? = null,
    serverIdOverride: ServerId? = null,
): HomeNetworkResponse =
    request(
        priority = priority,
        path = "messages/sync",
        serverIdOverride = serverIdOverride,
        query =
            listOfNotNull(
                "since_seq" to sinceSeq.toString(),
                "limit" to limit.toString(),
                channelId?.let { "channel_id" to it.value }
            )
    )

/**
 * `GET /api/channels/:id/threads`. A conversation refresh names every loaded message, so the ids go
 * out in batches of [CHANNEL_THREADS_PARENT_IDS_PER_REQUEST] and the answers, records keyed by parent
 * id, are joined. A batch that fails is the answer to the whole read: a partial record would read as
 * "the other parents have no replies".
 */
private suspend fun RaftNetworkClient.channelThreads(
    priority: DataRequestPriority,
    channelId: ChannelId,
    limit: Int? = null,
    parentMessageIds: List<MessageId>? = null,
    serverIdOverride: ServerId? = null,
    parseDispatcher: CoroutineDispatcher,
): HomeNetworkResponse {
    val batches =
        parentMessageIds
            .orEmpty()
            .map { it.value }
            .filter { it.isNotBlank() }
            .distinct()
            .chunked(CHANNEL_THREADS_PARENT_IDS_PER_REQUEST)
    if (batches.size <= 1) {
        return channelThreadsRequest(priority, channelId, limit, batches.firstOrNull(), serverIdOverride)
    }
    val summaries = linkedMapOf<String, JsonElement>()
    var last: HomeNetworkResponse? = null
    for (batch in batches) {
        val response = channelThreadsRequest(priority, channelId, limit, batch, serverIdOverride)
        if (!response.isSuccessful) return response
        val record =
            withContext(parseDispatcher) {
                response.bodyText?.let { body ->
                    runCatching { conversationRepositoryJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
                }
            }
        // Not a summary record: hand it on, the caller's parser refuses it as it would a single answer.
        if (record == null || "threads" in record) return response
        summaries.putAll(record)
        last = response
    }
    return checkNotNull(last).copy(bodyText = JsonObject(summaries).toString())
}

private suspend fun RaftNetworkClient.channelThreadsRequest(
    priority: DataRequestPriority,
    channelId: ChannelId,
    limit: Int?,
    parentMessageIds: List<String>?,
    serverIdOverride: ServerId?,
): HomeNetworkResponse =
    // Server `GET /api/channels/:id/threads` records `X-Raft-Fetch-Trigger` / `X-Raft-Fetch-Coalesced`
    // trace attributes when asked by `followed_not_listed_ask` (`slock#19099`); unlabelled callers
    // send empty headers identically to plain `request(...)`.
    requestWithHeaders(
        priority = priority,
        path = "channels/${channelId.value}/threads",
        headers = currentInboxFetchReasonHeaders(),
        serverIdOverride = serverIdOverride,
        query =
            listOfNotNull(
                limit?.let { "limit" to it.toString() },
                parentMessageIds?.let { "parentMessageIds" to it.joinToString(",") }
            )
    )

private suspend fun RaftNetworkClient.followedThreads(
    priority: DataRequestPriority,
    limit: Int,
    serverId: ServerId? = null,
    unreadOnly: Boolean = false,
    cursor: String? = null,
): HomeNetworkResponse =
    // Server records `GET /api/channels/threads/followed` under `activity.list.fetch`
    // (`list=followed_threads`) using the same `X-Raft-Fetch-Reason` / `ACTIVITY_LIST_FETCH_REASONS`
    // enum as inbox (botiverse/slock routes/channels.ts:1988, #proj-mobile:#163): cursor pages send
    // `page`, first pages send the caller's reason (no header if unlabelled, matching web so missed
    // call sites surface as `unknown` instead of inflating `initial`).
    requestWithHeaders(
        priority,
        "channels/threads/followed",
        headers =
            if (cursor != null) {
                mapOf(RaftFetchReasonHeader to InboxFetchReason.Page.wireValue)
            } else {
                currentInboxFetchReasonHeaders() + RaftStaleMaxAgeRequestHeaders
            },
        query =
            buildList {
                add("limit" to limit.toString())
                if (unreadOnly) add("unreadOnly" to "1")
                if (cursor != null) add("cursor" to cursor)
            },
        serverIdOverride = serverId
    )

/**
 * Task #164: the followed-threads list with the inbox's single RisingWave-overload retry (web slock
 * #11156 routes every followed-threads read through `getRwRead`): a `503 rw_overloaded` is read again
 * once after `Retry-After` (default 2 s, capped at 10 s). Backoff past that is the caller's recovery.
 */
private suspend fun RaftNetworkClient.followedThreadsWithRwOverloadRetry(
    priority: DataRequestPriority,
    limit: Int,
    serverId: ServerId? = null,
    unreadOnly: Boolean = false,
    cursor: String? = null,
): HomeNetworkResponse {
    val first = followedThreads(priority, limit, serverId, unreadOnly, cursor)
    val retryDelayMillis = first.rwOverloadRetryDelayMillis() ?: return first
    kotlinx.coroutines.delay(retryDelayMillis)
    return followedThreads(priority, limit, serverId, unreadOnly, cursor)
}

private suspend fun RaftNetworkClient.createOrOpenThread(
    priority: DataRequestPriority,
    channelId: ChannelId,
    bodyText: String,
    serverIdOverride: ServerId? = null,
): HomeNetworkResponse =
    request(
        priority = priority,
        path = "channels/${channelId.value}/threads",
        method = "POST",
        bodyText = bodyText,
        serverIdOverride = serverIdOverride,
    )

private suspend fun RaftNetworkClient.followThread(
    priority: DataRequestPriority,
    bodyText: String
): HomeNetworkResponse =
    requestIdempotent(priority = priority, path = "channels/threads/follow", method = "POST", bodyText = bodyText)

private suspend fun RaftNetworkClient.unfollowThread(
    priority: DataRequestPriority,
    bodyText: String
): HomeNetworkResponse =
    requestIdempotent(priority = priority, path = "channels/threads/unfollow", method = "POST", bodyText = bodyText)

private suspend fun RaftNetworkClient.markThreadDone(
    priority: DataRequestPriority,
    bodyText: String,
    serverId: ServerId? = null,
): HomeNetworkResponse =
    retryingReadMutationBusy {
        requestIdempotent(priority = priority, path = "channels/threads/done", method = "POST", serverIdOverride = serverId, bodyText = bodyText)
    }

private suspend fun RaftNetworkClient.markThreadUndone(
    priority: DataRequestPriority,
    bodyText: String
): HomeNetworkResponse =
    requestIdempotent(priority = priority, path = "channels/threads/undone", method = "POST", bodyText = bodyText)

private suspend fun RaftNetworkClient.attachmentUrl(
    priority: DataRequestPriority,
    attachmentId: AttachmentId
): HomeNetworkResponse =
    request(priority, "attachments/${attachmentId.value}/url")

private suspend fun RaftNetworkClient.attachmentUploadCapabilities(
    priority: DataRequestPriority
): HomeNetworkResponse =
    request(priority, "attachments/upload-capabilities")

private suspend fun RaftNetworkClient.channelFiles(
    priority: DataRequestPriority,
    channelId: ChannelId,
    limit: Int,
    cursor: String?
): HomeNetworkResponse =
    request(
        priority = priority,
        path = "channels/${channelId.value}/files",
        query = listOfNotNull("limit" to limit.toString(), cursor?.takeIf { it.isNotBlank() }?.let { "cursor" to it })
    )

private suspend fun RaftNetworkClient.sendMessage(
    priority: DataRequestPriority,
    bodyText: String,
    idempotent: Boolean = false,
): HomeNetworkResponse =
    if (idempotent) {
        requestIdempotent(priority = priority, path = SendMessagePath, method = "POST", bodyText = bodyText)
    } else {
        request(priority, SendMessagePath, method = "POST", bodyText = bodyText)
    }

private suspend fun RaftNetworkClient.executePendingMentionActions(
    priority: DataRequestPriority,
    bodyText: String
): HomeNetworkResponse =
    request(priority, "messages/mention-actions/execute", method = "POST", bodyText = bodyText)

class RealConversationRepository private constructor(
    private val sessionStore: RaftAuthSessionStore,
    private val networkClient: RaftNetworkClient,
    private val routeServerIdProvider: (() -> String?)? = null,
    private val warningLogger: (String) -> Unit = projectionRejectingDiagnosticsLogger,
    private val routeEnvironmentIdProvider: (() -> String?)? = null,
    /** Non-null only for the repository produced by [boundTo].  Direct upload sessions are
     * reservation-bearing mutations and must not be reachable through a selector-backed facade. */
    private val directSessionAuthority: RaftExpectedAuthBinding? = null,
    private val channelAuthorityStore: SharedChannelAuthorityStore? = null,
    private val channelEntityStore: SharedChannelEntityStore? = null,
    private val onThreadUnfollowed: ((ServerId, ChannelId) -> Unit)? = null,
    /**
     * Where conversation response bodies are decoded. Production keeps them off the store/caller
     * thread on [RaftJsonParseDispatcher]; virtual-time tests may pass an inline test dispatcher
     * so `withTimeoutOrNull` join budgets do not race off-scheduler parse threads.
     */
    private val parseDispatcher: CoroutineDispatcher = RaftJsonParseDispatcher,
) : ConversationRepository, ProgressiveConversationAttachmentUploader {
    private fun resolvedChannelAuthorityStore(): SharedChannelAuthorityStore? =
        channelAuthorityStore ?: RaftDataStoreRegistry.currentOrNull()?.channelAuthorityStore

    private fun resolvedChannelEntityStore(): SharedChannelEntityStore? =
        channelEntityStore ?: RaftDataStoreRegistry.currentOrNull()?.channelEntityStore
    /**
     * Upper bound the targeted reply-summary join waits for the account-wide followed-thread
     * list (task #1142). Channel summaries are the authority for reply rows; the followed list
     * only decorates them with `isThreadFollowed`. On accounts following many threads that list
     * is multi-megabyte and a slow link never delivered it before the user left, so the join
     * never ran and an anchored channel page showed no reply rows at all. Tests shrink this.
     */
    @RaftCoreInternalApi var followedSummariesJoinBudgetMillis: Long = FOLLOWED_SUMMARIES_JOIN_BUDGET_MILLIS

    private val taskConversationParentFlights =
        PrioritySingleFlight<TaskConversationContextFlightKey, ConversationSummary?>()
    private val taskConversationTaskFlights =
        PrioritySingleFlight<TaskConversationContextFlightKey, TaskSummary?>()

    /**
     * Hands fa151b10: the thread store's initial access lookup and the page's task bar both read a
     * conversation's ref as the page opens; overlapping reads share one `GET /channels/:id`.
     * Keyed by principal, server and conversation.
     */
    private val taskConversationRefFlights =
        PrioritySingleFlight<Triple<String, String, String>, DataResult<TaskConversationChannelRef>>()

    /**
     * Hands 4cf4c781: the last ref / parent / task seen per task conversation (insertion-ordered,
     * bounded). The ref never changes; the parent here only names the title (write authority is
     * always read fresh); the task is reused for [taskConversationTaskReuseMillis].
     */
    private val recentTaskConversationsLock = SynchronizedObject()
    private val recentTaskConversations = LinkedHashMap<TaskConversationContextFlightKey, RecentTaskConversation>()
    @RaftCoreInternalApi var taskConversationTaskReuseMillis: Long = TASK_CONVERSATION_TASK_REUSE_MILLIS
    @RaftCoreInternalApi var taskConversationTimeSource: TimeSource = TimeSource.Monotonic

    /** Public compatibility constructor for ordinary selector-backed repositories. */
    @OptIn(RaftCoreInternalApi::class)
    constructor(
        sessionStore: RaftAuthSessionStore,
        networkClient: RaftNetworkClient,
        routeServerIdProvider: (() -> String?)? = null,
        warningLogger: (String) -> Unit = projectionRejectingDiagnosticsLogger,
        routeEnvironmentIdProvider: (() -> String?)? = null,
        onThreadUnfollowed: ((ServerId, ChannelId) -> Unit)? = null,
        parseDispatcher: CoroutineDispatcher = RaftJsonParseDispatcher,
    ) : this(
        sessionStore = sessionStore,
        networkClient = networkClient,
        routeServerIdProvider = routeServerIdProvider,
        warningLogger = warningLogger,
        routeEnvironmentIdProvider = routeEnvironmentIdProvider,
        directSessionAuthority = null,
        channelAuthorityStore = null,
        channelEntityStore = null,
        onThreadUnfollowed = onThreadUnfollowed,
        parseDispatcher = parseDispatcher,
    )

    @RaftCoreInternalApi
    constructor(
        sessionStore: RaftAuthSessionStore,
        networkClient: RaftNetworkClient,
        routeServerIdProvider: (() -> String?)? = null,
        warningLogger: (String) -> Unit = projectionRejectingDiagnosticsLogger,
        routeEnvironmentIdProvider: (() -> String?)? = null,
        channelAuthorityStore: SharedChannelAuthorityStore?,
        channelEntityStore: SharedChannelEntityStore? = null,
        onThreadUnfollowed: ((ServerId, ChannelId) -> Unit)? = null,
        parseDispatcher: CoroutineDispatcher = RaftJsonParseDispatcher,
    ) : this(
        sessionStore = sessionStore,
        networkClient = networkClient,
        routeServerIdProvider = routeServerIdProvider,
        warningLogger = warningLogger,
        routeEnvironmentIdProvider = routeEnvironmentIdProvider,
        directSessionAuthority = null,
        channelAuthorityStore = channelAuthorityStore,
        channelEntityStore = channelEntityStore,
        onThreadUnfollowed = onThreadUnfollowed,
        parseDispatcher = parseDispatcher,
    )

    /**
     * Build a repository pinned to one transient route-authority witness.  The returned instance
     * shares the same auth store but every request (including direct-session compensation) goes
     * through the bound network-client seam.  Callers must capture this once and reuse it for the
     * complete operation; constructing a fresh unbound repository for cleanup would reopen the
     * account/server race this seam is intended to close.
     */
    @RaftCoreInternalApi fun boundTo(expectedAuthority: RaftExpectedAuthBinding): RealConversationRepository? {
        if (networkClient !is AuthorityBoundRaftNetworkClient) return null
        if (
            expectedAuthority.accountId.trim().isBlank() ||
            expectedAuthority.accessToken.isBlank() ||
            expectedAuthority.refreshToken.isBlank() ||
            expectedAuthority.serverId.trim().isBlank() ||
            expectedAuthority.environmentId.normalizedEnvironmentId().isBlank()
        ) {
            return null
        }
        return RealConversationRepository(
            sessionStore = sessionStore,
            networkClient = networkClient.boundTo(expectedAuthority),
            // A bound operation must not re-read a mutable route-server selector.  Pin the
            // repository context to the witness as well as the network client; otherwise a
            // remount could make currentContext() validate one server while the transport sends
            // another.
            routeServerIdProvider = { expectedAuthority.serverId },
            routeEnvironmentIdProvider = { expectedAuthority.environmentId },
            warningLogger = warningLogger,
            directSessionAuthority = expectedAuthority,
            channelAuthorityStore = channelAuthorityStore,
            channelEntityStore = channelEntityStore,
            onThreadUnfollowed = onThreadUnfollowed,
            parseDispatcher = parseDispatcher,
        )
    }

    /**
     * Capture one bound repository/coordinator for the complete Gallery direct-session lifecycle.
     * Keeping this factory next to [boundTo] makes it difficult for a caller to accidentally use
     * an unbound repository for capability admission or compensation.
     */
    @RaftCoreInternalApi fun directAttachmentUploadOperation(
        expectedAuthority: RaftExpectedAuthBinding,
        diagnosticsLogger: (String) -> Unit = {},
        resumeKeyStore: ChunkedUploadResumeKeyStore = RaftProcessChunkedUploadResumeKeys.store,
    ): DirectAttachmentUploadOperation? {
        // Long chunked/direct uploads span multiple minutes; survive transparent token refreshes
        // for the same (environment, account, server) while failing closed on any identity change.
        val uploadAuthority = expectedAuthority.copy(allowTokenRotation = true)
        return boundTo(uploadAuthority)?.let { boundRepository ->
            DirectAttachmentUploadOperation(
                authority = uploadAuthority,
                coordinator = DirectAttachmentUploadCoordinator(
                    repository = boundRepository,
                    authority = uploadAuthority,
                    resumeKeyStore = resumeKeyStore,
                    diagnosticsLogger = diagnosticsLogger,
                )
            )
        }
    }

    override suspend fun getConversationDetail(
        channelId: ChannelId,
        priority: DataRequestPriority,
    ): DataResult<ConversationSummary> {
        val context = currentContext() ?: return authRequired()
        val authorityStore = resolvedChannelAuthorityStore()
        val authorityToken = authorityStore?.captureRequestToken(context.server.id.value)
        val entityStore = resolvedChannelEntityStore()
        val entityToken = entityStore?.beginRequest(context.server.id.value)
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.request(
                    priority = priority,
                    path = "channels/${channelId.value}",
                    serverIdOverride = context.server.id,
                )
            },
            source = "conversation_detail",
            mapper = { bodyText ->
                if (authorityStore != null && authorityToken != null) {
                    parseChannelViewerAuthority(bodyText)?.let { (parsedChannelId, authority) ->
                        authorityStore.writeSingleAnswer(authorityToken, parsedChannelId, authority)
                    }
                }
                val summary =
                    parseRaftChannelDetail(bodyText, warningLogger)
                        ?.toConversationSummary()
                        ?.normalizeSyntheticChannelMembership()
                        ?: throw IllegalStateException("Conversation detail response missing channel")
                if (entityStore != null && entityToken != null) {
                    summary.toCanonicalChannelEntity(context.server.id)?.let { entity ->
                        entityStore.ingestChannelDetail(entityToken, entity)
                    }
                }
                summary
            },
        )
    }

    override suspend fun getLatestChannelMessage(
        channelId: ChannelId,
        priority: DataRequestPriority,
    ): DataResult<Message> {
        val context = currentContext() ?: return authRequired()
        val result =
            executeConversation(
                emptyReason = EmptyReason.NoMessages,
                block = {
                    networkClient.channelMessages(
                        priority = priority,
                        channelId = channelId,
                        limit = 1,
                        serverIdOverride = context.server.id,
                    )
                },
                emptyWhen = { it.messages.isEmpty() },
                source = "messages_channel_latest",
                mapper = { bodyText ->
                    parseSharedChannelMessages(
                        bodyText = bodyText,
                        fallbackThreadId = ThreadId(channelId.value),
                        diagnostics = warningLogger,
                    ).requireReadable("messages_channel_latest")
                }
            )
        return when (result) {
            is DataResult.Content -> {
                val latest = result.data.messages.firstOrNull()
                if (latest != null) {
                    DataResult.Content(latest)
                } else {
                    DataResult.Empty(EmptyReason.NoMessages)
                }
            }
            is DataResult.Empty -> result
            is DataResult.Error -> result
            is DataResult.NoPermission -> result
        }
    }

    override suspend fun getAttachmentUploadCapabilities(): DataResult<AttachmentUploadCapabilities> {
        currentContext() ?: return authRequired()
        return executeConversation(
            emptyReason = EmptyReason.NoSettingsAvailable,
            block = { networkClient.attachmentUploadCapabilities(DataRequestPriority.Foreground) },
            source = "attachment_upload_capabilities",
            bodyEventFields = ::attachmentUploadCapabilitiesBodyTelemetry,
            mapper = ::parseSharedAttachmentUploadCapabilities
        )
    }

    override suspend fun createAttachmentUploadSession(
        request: AttachmentUploadSessionCreateRequest
    ): DataResult<AttachmentUploadSessionCreateResult> {
        if (directSessionAuthority == null) return directSessionAuthorityRequired()
        val context = currentContext() ?: return authRequired()
        if (request.channelId.value.isBlank() || request.filename.isBlank() || request.mimeType.isBlank() ||
            request.sizeBytes <= 0L || request.clientRequestId.isBlank()
        ) {
            return DataResult.Error(ScreenError("attachment_upload_session_invalid_request", retryable = false, traceId = null))
        }
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.createAttachmentUploadSession(
                    priority = DataRequestPriority.Foreground,
                    request = request,
                    serverIdOverride = context.server.id,
                )
            },
            source = "attachment_upload_session_create",
            mapper = ::parseSharedAttachmentUploadSessionCreate,
        )
    }

    override suspend fun putAttachmentUploadBytes(
        upload: AttachmentUploadSessionPut,
        bytes: ByteArray,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): DataResult<Unit> {
        if (directSessionAuthority == null) return directSessionAuthorityRequired()
        currentContext() ?: return authRequired()
        if (bytes.isEmpty()) {
            return DataResult.Error(ScreenError("attachment_upload_session_empty_body", retryable = false, traceId = null))
        }
        return executeAttachmentUploadUnit(
            source = "attachment_upload_session_put_bytes",
            block = {
                networkClient.putAttachmentUploadBytes(
                    priority = DataRequestPriority.Foreground,
                    upload = upload,
                    bytes = bytes,
                    onUploadProgress = onUploadProgress,
                )
            }
        )
    }

    override suspend fun putAttachmentUploadFile(
        upload: AttachmentUploadSessionPut,
        file: PlatformFile,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): DataResult<Unit> {
        if (directSessionAuthority == null) return directSessionAuthorityRequired()
        currentContext() ?: return authRequired()
        if (file.fileRef.isNullOrBlank() && file.bytes.isEmpty()) {
            return DataResult.Error(ScreenError("attachment_upload_session_empty_body", retryable = false, traceId = null))
        }
        return executeAttachmentUploadUnit(
            source = "attachment_upload_session_put_file",
            block = {
                networkClient.putAttachmentUploadFile(
                    priority = DataRequestPriority.Foreground,
                    upload = upload,
                    file = file,
                    onUploadProgress = onUploadProgress,
                )
            }
        )
    }

    override suspend fun prepareAttachmentUploadFile(
        file: PlatformFile,
    ): DataResult<PlatformFile> {
        if (directSessionAuthority == null) return directSessionAuthorityRequired()
        currentContext() ?: return authRequired()
        val normalizedRef = file.fileRef?.trim()?.takeIf { it.isNotBlank() }
        if (normalizedRef != null && file.bytes.isNotEmpty()) {
            return DataResult.Error(
                ScreenError("attachment_file_input_conflict", retryable = false, traceId = null)
            )
        }
        val preparation = networkClient.prepareAttachmentUploadFile(
            file.copy(fileRef = normalizedRef)
        )
        return when (preparation) {
            is RaftPlatformFilePreparationResult.Ready -> {
                val size = preparation.sizeBytes
                if (size <= 0L) {
                    DataResult.Error(ScreenError("attachment_size_unavailable", retryable = false, traceId = null))
                } else {
                    DataResult.Content(
                        file.copy(
                            fileRef = normalizedRef,
                            sizeBytes = size,
                            lastModifiedMillis = preparation.lastModifiedMillis ?: file.lastModifiedMillis,
                        )
                    )
                }
            }
            is RaftPlatformFilePreparationResult.Rejected ->
                if (preparation.code == "auth_authority_changed") {
                    DataResult.Error(ScreenError("auth_authority_changed", retryable = true, traceId = null))
                } else {
                    DataResult.Error(
                        ScreenError(
                            code = preparation.code.ifBlank { "attachment_size_unavailable" },
                            retryable = preparation.retryable,
                            traceId = null,
                        )
                    )
                }
        }
    }

    override suspend fun completeAttachmentUploadSession(
        uploadId: String
    ): DataResult<AttachmentUploadSessionCompleteResult> {
        if (directSessionAuthority == null) return directSessionAuthorityRequired()
        val context = currentContext() ?: return authRequired()
        val normalizedId = uploadId.trim()
        if (normalizedId.isBlank()) {
            return DataResult.Error(ScreenError("attachment_upload_session_invalid_request", retryable = false, traceId = null))
        }
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.completeAttachmentUploadSession(
                    priority = DataRequestPriority.Foreground,
                    uploadId = normalizedId,
                    serverIdOverride = context.server.id,
                )
            },
            source = "attachment_upload_session_complete",
            mapper = ::parseSharedAttachmentUploadSessionComplete,
        )
    }

    override suspend fun cancelAttachmentUploadSession(
        uploadId: String
    ): DataResult<AttachmentUploadSessionView> {
        if (directSessionAuthority == null) return directSessionAuthorityRequired()
        val context = currentContext() ?: return authRequired()
        val normalizedId = uploadId.trim()
        if (normalizedId.isBlank()) {
            return DataResult.Error(ScreenError("attachment_upload_session_invalid_request", retryable = false, traceId = null))
        }
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.cancelAttachmentUploadSession(
                    priority = DataRequestPriority.Foreground,
                    uploadId = normalizedId,
                    serverIdOverride = context.server.id,
                )
            },
            source = "attachment_upload_session_cancel",
            mapper = ::parseSharedAttachmentUploadSessionView,
        )
    }

    override suspend fun statusAttachmentUploadSession(
        uploadId: String
    ): DataResult<AttachmentUploadSessionView> {
        if (directSessionAuthority == null) return directSessionAuthorityRequired()
        val context = currentContext() ?: return authRequired()
        val normalizedId = uploadId.trim()
        if (normalizedId.isBlank()) {
            return DataResult.Error(ScreenError("attachment_upload_session_invalid_request", retryable = false, traceId = null))
        }
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.statusAttachmentUploadSession(
                    priority = DataRequestPriority.Foreground,
                    uploadId = normalizedId,
                    serverIdOverride = context.server.id,
                )
            },
            source = "attachment_upload_session_status",
            mapper = ::parseSharedAttachmentUploadSessionView,
        )
    }

    override suspend fun listActiveAttachmentUploadSessions(
        channelId: ChannelId,
    ): DataResult<List<AttachmentUploadRecoveryView>> {
        if (directSessionAuthority == null) return directSessionAuthorityRequired()
        val context = currentContext() ?: return authRequired()
        if (channelId.value.isBlank()) {
            return DataResult.Error(ScreenError("attachment_upload_session_invalid_request", retryable = false, traceId = null))
        }
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.listActiveAttachmentUploadSessions(
                    priority = DataRequestPriority.Foreground,
                    channelId = channelId,
                    serverIdOverride = context.server.id,
                )
            },
            source = "attachment_upload_sessions_active",
            mapper = ::parseSharedAttachmentUploadRecoveryList,
        )
    }

    override suspend fun getAttachmentUploadSessionParts(
        uploadId: String,
    ): DataResult<AttachmentUploadPartsView> {
        if (directSessionAuthority == null) return directSessionAuthorityRequired()
        val context = currentContext() ?: return authRequired()
        val normalizedId = uploadId.trim()
        if (normalizedId.isBlank()) {
            return DataResult.Error(ScreenError("attachment_upload_session_invalid_request", retryable = false, traceId = null))
        }
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.getAttachmentUploadSessionParts(
                    priority = DataRequestPriority.Foreground,
                    uploadId = normalizedId,
                    serverIdOverride = context.server.id,
                )
            },
            source = "attachment_upload_session_parts",
            mapper = ::parseSharedAttachmentUploadPartsView,
        )
    }

    override suspend fun getAttachmentUploadPartUrls(
        uploadId: String,
        partNumbers: List<Int>,
    ): DataResult<AttachmentUploadPartUrlsResponse> {
        if (directSessionAuthority == null) return directSessionAuthorityRequired()
        val context = currentContext() ?: return authRequired()
        val normalizedId = uploadId.trim()
        if (normalizedId.isBlank() || partNumbers.isEmpty()) {
            return DataResult.Error(ScreenError("attachment_upload_session_invalid_request", retryable = false, traceId = null))
        }
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.getAttachmentUploadPartUrls(
                    priority = DataRequestPriority.Foreground,
                    uploadId = normalizedId,
                    partNumbers = partNumbers,
                    serverIdOverride = context.server.id,
                )
            },
            source = "attachment_upload_session_part_urls",
            mapper = ::parseSharedAttachmentUploadPartUrlsResponse,
        )
    }

    override suspend fun putAttachmentUploadPart(
        part: AttachmentUploadPartUrl,
        file: PlatformFile,
        offsetBytes: Long,
        lengthBytes: Long,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): DataResult<AttachmentUploadPartPutOutcome> {
        if (directSessionAuthority == null) return directSessionAuthorityRequired()
        currentContext() ?: return authRequired()
        val hasFileRef = file.fileRef?.trim()?.isNotBlank() == true
        if (hasFileRef && file.bytes.isNotEmpty()) {
            return DataResult.Error(ScreenError("attachment_file_input_conflict", retryable = false, traceId = null))
        }
        if (offsetBytes < 0L || lengthBytes <= 0L) {
            return DataResult.Error(ScreenError("attachment_upload_session_invalid_request", retryable = false, traceId = null))
        }
        val response =
            try {
                if (hasFileRef) {
                    networkClient.putAttachmentUploadPartFileRange(
                        priority = DataRequestPriority.Foreground,
                        part = part,
                        file = file,
                        offsetBytes = offsetBytes,
                        lengthBytes = lengthBytes,
                        onUploadProgress = onUploadProgress,
                    )
                } else {
                    val start = offsetBytes.toInt()
                    val end = (offsetBytes + lengthBytes).toInt()
                    if (offsetBytes > Int.MAX_VALUE.toLong() || end > file.bytes.size || start > end) {
                        return DataResult.Error(
                            ScreenError("attachment_upload_session_invalid_request", retryable = false, traceId = null)
                        )
                    }
                    networkClient.putAttachmentUploadPartBytes(
                        priority = DataRequestPriority.Foreground,
                        part = part,
                        bytes = file.bytes.copyOfRange(start, end),
                        onUploadProgress = onUploadProgress,
                    )
                }
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return DataResult.Content(
                    AttachmentUploadPartPutOutcome(
                        kind = AttachmentUploadPartPutOutcomeKind.Transient,
                        httpStatus = null,
                    )
                )
            }
        val outcome = classifyAttachmentUploadPartPutResponse(response)
        return DataResult.Content(outcome)
    }

    override suspend fun computeAttachmentUploadFileHeadSha256(
        file: PlatformFile,
        headBytes: Long,
    ): String? {
        if (directSessionAuthority == null) return null
        currentContext() ?: return null
        return networkClient.computeAttachmentUploadFileHeadSha256(file, headBytes)
    }

    override suspend fun discardDraftAttachment(
        serverId: ServerId?,
        attachmentId: AttachmentId,
    ): DataResult<Unit> {
        val context = currentContext() ?: return authRequired()
        val normalizedId = attachmentId.value.trim()
        if (!isSafeDraftAttachmentIdSegment(normalizedId)) {
            return DataResult.Error(ScreenError(code = "invalid_input", retryable = false, traceId = null))
        }
        val targetServerId =
            directSessionAuthority?.serverId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId)
                ?: serverId?.value?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId)
                ?: context.server.id
        return try {
            val response =
                networkClient.discardDraftAttachment(
                    priority = DataRequestPriority.Foreground,
                    attachmentId = normalizedId,
                    serverIdOverride = targetServerId,
                )
            if (isDraftAttachmentDiscardSuccess(response)) {
                warningLogger(
                    "conversation_draft_attachment_discard code=${response.code} result=content"
                )
                DataResult.Content(Unit)
            } else {
                response.toConversationDataError()
            }
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            throw cancellation
        } catch (exception: Exception) {
            warningLogger(
                "conversation_draft_attachment_discard_failed exception=${exception::class.simpleName}"
            )
            DataResult.Error(ScreenError(code = "network_request_failed", retryable = true, traceId = null))
        }
    }
    override suspend fun getThread(
        threadId: ThreadId,
        includeFollowedSummaries: Boolean,
        limit: Int
    ): DataResult<ThreadSnapshot> = getThread(threadId, includeFollowedSummaries, limit, captureRawMessagePage = false)

    override suspend fun getThread(
        threadId: ThreadId,
        includeFollowedSummaries: Boolean,
        limit: Int,
        captureRawMessagePage: Boolean
    ): DataResult<ThreadSnapshot> {
        val context = currentContext() ?: return authRequired()
        val messageLimit = limit.coerceAtLeast(1)
        return loadChannelMessages(
            context = context,
            threadId = threadId,
            messageLimit = messageLimit,
            block = {
                networkClient.channelMessages(
                    DataRequestPriority.Foreground,
                    ChannelId(threadId.value),
                    messageLimit,
                    serverIdOverride = context.server.id,
                )
            },
            source = "messages_channel",
            includeChannelSummaries = includeFollowedSummaries,
            includeFollowedSummaries = includeFollowedSummaries,
            hydrateConversationDetail = true,
            captureRawMessagePage = captureRawMessagePage,
        )
    }

    override suspend fun getThreadReplySummaries(
        threadId: ThreadId,
        parentMessageIds: List<MessageId>
    ): DataResult<ThreadReplySummariesSnapshot> = coroutineScope {
        val context = currentContext() ?: return@coroutineScope authRequired()
        val visibleParentMessageIds = parentMessageIds.distinct()
        if (visibleParentMessageIds.isEmpty()) {
            return@coroutineScope DataResult.Content(ThreadReplySummariesSnapshot(threads = emptyList()))
        }
        val loadStartedAt = TimeSource.Monotonic.markNow()
        warningLogger(
            "thread_summary_load_start threadId=${threadId.value} " +
                "parentMessageIds=${visibleParentMessageIds.size}"
        )
        val channelSummariesDeferred =
            async {
                executeConversation(
                    emptyReason = EmptyReason.NoInboxItems,
                    block = {
                        networkClient.channelThreads(
                            priority = DataRequestPriority.Visible,
                            channelId = ChannelId(threadId.value),
                            parentMessageIds = visibleParentMessageIds,
                            serverIdOverride = context.server.id,
                            parseDispatcher = parseDispatcher,
                        )
                    },
                    emptyWhen = { false },
                    source = "thread_summary_channel_threads",
                    mapper = { bodyText -> parseChannelThreadListSnapshotFromBody(bodyText, context) }
                )
            }
        val followedSummariesDeferred =
            async {
                executeConversation(
                    emptyReason = EmptyReason.NoInboxItems,
                    block = {
                        networkClient.followedThreads(
                            DataRequestPriority.Visible,
                            MESSAGE_PAGE_LIMIT,
                            context.server.id,
                        )
                    },
                    emptyWhen = { false },
                    source = "thread_summary_followed_threads",
                    mapper = { bodyText -> parseFollowedThreadListSnapshotFromBody(bodyText, context) }
                )
            }
        val channelSummaries = channelSummariesDeferred.await()
        // Task #1142: never let the account-wide followed list gate the channel summaries.
        val followedSummaries =
            withTimeoutOrNull(followedSummariesJoinBudgetMillis) { followedSummariesDeferred.await() }
        if (followedSummaries == null) {
            followedSummariesDeferred.cancel()
            warningLogger(
                "thread_summary_followed_budget_exceeded threadId=${threadId.value} " +
                    "budgetMs=$followedSummariesJoinBudgetMillis"
            )
        }
        val channelThreads =
            (channelSummaries as? DataResult.Content)
                ?.data
                ?.threads
                .orEmpty()
        val followedForChannel =
            (followedSummaries as? DataResult.Content)
                ?.data
                ?.threads
                ?.filter { it.parentChannelId?.value == threadId.value }
                .orEmpty()
        val followedThreadKeys = followedForChannel.mapTo(mutableSetOf()) { it.key }
        val mergedThreads = (channelThreads + followedForChannel).distinctBy { it.key }
        warningLogger(
            "thread_summary_load_result threadId=${threadId.value} " +
                "channelSummaries=${channelThreads.size} followedSummaries=${followedForChannel.size} " +
                "followedList=${if (followedSummaries == null) "budget_exceeded" else "ok"} " +
                "mergedSummaries=${mergedThreads.size} durationMs=${loadStartedAt.elapsedNow().inWholeMilliseconds}"
        )
        val channelSummariesAuthoritative = channelSummaries is DataResult.Content
        val channelSummaryParentIds =
            if (channelSummariesAuthoritative) {
                channelThreads.mapNotNull { it.parentMessageId?.value?.trim()?.takeIf(String::isNotEmpty) }.toSet()
            } else {
                emptySet()
            }
        if (channelSummaries is DataResult.NoPermission) {
            DataResult.NoPermission(channelSummaries.blocker)
        } else if (channelSummaries is DataResult.Error && followedSummaries !is DataResult.Content) {
            DataResult.Error(channelSummaries.error)
        } else {
            DataResult.Content(
                ThreadReplySummariesSnapshot(
                    threads = mergedThreads,
                    followedThreadKeys = followedThreadKeys,
                    channelSummariesAuthoritative = channelSummariesAuthoritative,
                    channelSummaryParentIds = channelSummaryParentIds,
                )
            )
        }
    }

    override suspend fun getReplyThread(
        parentChannelId: ChannelId,
        parentMessageId: MessageId,
        includeFollowedSummaries: Boolean,
        limit: Int
    ): DataResult<ThreadSnapshot> =
        getReplyThread(
            parentChannelId = parentChannelId,
            parentMessageId = parentMessageId,
            includeFollowedSummaries = includeFollowedSummaries,
            limit = limit,
            priority = DataRequestPriority.Foreground
        )

    override suspend fun getReplyThread(
        parentChannelId: ChannelId,
        parentMessageId: MessageId,
        includeFollowedSummaries: Boolean,
        limit: Int,
        priority: DataRequestPriority
    ): DataResult<ThreadSnapshot> =
        getReplyThread(
            parentChannelId = parentChannelId,
            parentMessageId = parentMessageId,
            includeFollowedSummaries = includeFollowedSummaries,
            limit = limit,
            priority = priority,
            captureRawMessagePage = false
        )

    override suspend fun getReplyThread(
        parentChannelId: ChannelId,
        parentMessageId: MessageId,
        includeFollowedSummaries: Boolean,
        limit: Int,
        priority: DataRequestPriority,
        captureRawMessagePage: Boolean
    ): DataResult<ThreadSnapshot> {
        val context = currentContext() ?: return authRequired()
        val messageLimit = limit.coerceAtLeast(1)
        return loadReplyThread(
            context = context,
            parentChannelId = parentChannelId,
            parentMessageId = parentMessageId,
            messageLimit = messageLimit,
            priority = priority,
            captureRawMessagePage = captureRawMessagePage
        )
    }

    override suspend fun getMessageContext(messageId: MessageId, channelId: ChannelId?): DataResult<ThreadSnapshot> =
        getMessageContext(messageId, channelId, DataRequestPriority.Foreground)

    override suspend fun getMessageContext(
        messageId: MessageId,
        channelId: ChannelId?,
        priority: DataRequestPriority
    ): DataResult<ThreadSnapshot> = loadMessageContext(messageId, channelId, priority, includeConversationDetail = true)

    override suspend fun getMessageContextInConversation(
        messageId: MessageId,
        channelId: ChannelId?,
        expectedConversationId: ChannelId,
        priority: DataRequestPriority,
    ): DataResult<ThreadSnapshot> =
        loadMessageContext(
            messageId = messageId,
            channelId = channelId,
            priority = priority,
            includeConversationDetail = true,
            expectedConversationId = expectedConversationId.takeIf { it.value.isNotBlank() },
        )

    override suspend fun resolveMessageContext(messageId: MessageId, channelId: ChannelId?): DataResult<ThreadSnapshot> =
        loadMessageContext(messageId, channelId, DataRequestPriority.Foreground, includeConversationDetail = false)

    private suspend fun loadMessageContext(
        messageId: MessageId,
        channelId: ChannelId?,
        priority: DataRequestPriority,
        includeConversationDetail: Boolean,
        /** See [ConversationRepository.getMessageContextInConversation]: its detail is read beside the context. */
        expectedConversationId: ChannelId? = null,
    ): DataResult<ThreadSnapshot> = coroutineScope {
        val context = currentContext() ?: return@coroutineScope authRequired()
        // artin 11-12 (Activity opens slowly): the page already names its conversation, so its header detail
        // does not wait for the context round trip. Dropped below when the context lands elsewhere.
        val earlyDetail =
            expectedConversationId
                ?.takeIf { includeConversationDetail }
                ?.let { expected ->
                    expected to async { loadConversationDetailWithReadSeq(expected, priority, context.server.id) }
                }
        var canonicalTargetKind: String? = null
        val result = executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.messageContext(
                    priority = priority,
                    messageId = messageId,
                    channelId = channelId,
                    serverIdOverride = context.server.id,
                )
            },
            emptyWhen = { it.messages.isEmpty() && it.parentMessage == null },
            source = "messages_context",
            mapper = { bodyText ->
                val fallbackThreadId = ThreadId(messageId.value)
                val payload = parseSharedMessageContext(bodyText, fallbackThreadId, warningLogger).requireReadable("messages_context")
                canonicalTargetKind = payload.canonicalTarget?.kind
                val resolvedThreadId = payload.channelId?.let { ThreadId(it.value) } ?: fallbackThreadId
                buildSharedThreadSnapshot(
                    payload = payload,
                    threadId = resolvedThreadId,
                    canLoadMoreBefore = payload.hasOlder,
                    canLoadMoreAfter = payload.hasNewer,
                    highlightedMessageId = payload.targetMessageId ?: messageId,
                    diagnostics = warningLogger,
                    // Task #14 part C: the anchor context page is persisted too. The endpoint takes no limit
                    // (its edges are the response's own `hasOlder` / `hasNewer`), so none is recorded.
                ).copy(rawMessagePage = rawMessagePageWitness(bodyText, requestedLimit = 0))
            }
        )
        if (!includeConversationDetail) return@coroutineScope result
        val snapshot =
            (result as? DataResult.Content)?.data
                ?: run {
                    earlyDetail?.second?.cancel()
                    return@coroutineScope result
                }
        val detailChannelId =
            snapshot.conversation.channelId ?: channelId
                ?: run {
                    earlyDetail?.second?.cancel()
                    return@coroutineScope result
                }
        val detailResult =
            if (earlyDetail != null && earlyDetail.first == detailChannelId) {
                earlyDetail.second.await()
            } else {
                earlyDetail?.second?.cancel()
                loadConversationDetailWithReadSeq(detailChannelId, priority, context.server.id)
            }
        DataResult.Content(
            snapshot.withConversationDetail(
                detail = detailResult?.summary,
                canonicalReplyThread = canonicalTargetKind == RaftThreadSurfaceKind.ReplyThread,
                serverMaxReadSeq = detailResult?.serverMaxReadSeq,
            )
        )
    }

    private data class LoadedConversationDetail(
        val summary: ConversationSummary,
        val serverMaxReadSeq: Long?,
    )

    private suspend fun loadConversationDetail(
        channelId: ChannelId,
        priority: DataRequestPriority,
        serverId: ServerId,
    ): ConversationSummary? = loadConversationDetailWithReadSeq(channelId, priority, serverId)?.summary

    private suspend fun loadConversationDetailWithReadSeq(
        channelId: ChannelId,
        priority: DataRequestPriority,
        serverId: ServerId,
    ): LoadedConversationDetail? {
        val authorityStore = resolvedChannelAuthorityStore()
        val authorityToken = authorityStore?.captureRequestToken(serverId.value)
        val response =
            try {
                networkClient.request(
                    priority = priority,
                    path = "channels/${channelId.value}",
                    serverIdOverride = serverId,
                )
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                throw cancellation
            } catch (exception: Exception) {
                warningLogger(
                    "conversation_detail_unavailable channelId=${channelId.value} " +
                        "exception=${exception::class.simpleName}"
                )
                return null
            }
        if (!response.isSuccessful) {
            warningLogger("conversation_detail_unavailable channelId=${channelId.value} status=${response.code}")
            return null
        }
        val bodyText = response.bodyText.orEmpty()
        if (authorityStore != null && authorityToken != null) {
            parseChannelViewerAuthority(bodyText)?.let { (parsedChannelId, authority) ->
                authorityStore.writeSingleAnswer(authorityToken, parsedChannelId, authority)
            }
        }
        val parsedDetailRow = parseRaftChannelDetail(bodyText, warningLogger)
        val parsedDetail = parsedDetailRow?.toConversationSummary()
        if (parsedDetail == null) {
            warningLogger("conversation_detail_parse_failed channelId=${channelId.value}")
            return null
        }
        val serverMaxReadSeq = parsedDetailRow.readStateV1Hydrate?.maxReadSeq ?: parsedDetailRow.readStateMaxReadSeq
        // Server `GET /channels/:id` computes `joined = isChannelHuman(channel.id, userId)` which
        // is always false for `type = "thread"` and `type = "task"` channels (they carry no
        // `channel_humans` rows; write authority belongs to the parent channel). Mark membership
        // unknown so synthetic channel details never stamp `joined = false` onto snapshots or caches.
        val detail = parsedDetail.normalizeSyntheticChannelMembership()
        val taskConversation = parseTaskConversationChannelDetail(bodyText)
            ?: return LoadedConversationDetail(detail, serverMaxReadSeq)
        return LoadedConversationDetail(
            summary = loadTaskConversationDetail(detail, taskConversation, priority, serverId),
            serverMaxReadSeq = serverMaxReadSeq,
        )
    }

    /**
     * Task v2: a task conversation's header and write authority come from its task and the task's
     * channel (the conversation has no member rows): the parent channel detail and the task row
     * from `GET /api/tasks/channel/:parentChannelId`. Either may fail; see
     * [withTaskConversationContext] for the fail-closed defaults.
     */
    private suspend fun loadTaskConversationDetail(
        detail: ConversationSummary,
        taskConversation: TaskConversationChannelRef,
        priority: DataRequestPriority,
        serverId: ServerId,
    ): ConversationSummary {
        // Hands 4cf4c781: write authority is the parent channel's alone, so the load waits only for
        // the parent detail. The task (title only) is used when a recent fetch has it; otherwise the
        // title is left pending (blank) and [loadTaskConversationTitle] fills it in.
        // Do NOT reuse a stale cached parent as authoritative membership when the live parent fetch
        // fails (including 403/404 after leave/removal, or stale unjoined after join): passing
        // `parent = null` sets `membershipKnown = false` so SharedThreadStore preserves live Home /
        // in-memory membership without flashing Join or resurrecting stale access.
        val key = taskConversationContextKey(serverId, taskConversation)
        val fetchedParent =
            taskConversationParentFlights.run(key, priority) {
                loadConversationDetail(taskConversation.parentChannelId, priority, serverId)
                    ?.takeUnless { it.kind == ConversationKind.Task }
            }
        recordRecentTaskConversation(key, taskConversation, fetchedParent)
        val task = recentTaskConversationTask(key)
        warningLogger(
            "task_conversation_detail channelId=${taskConversation.conversationChannelId.value} " +
                "parentChannelId=${taskConversation.parentChannelId.value} taskId=${taskConversation.taskId.value} " +
                "parent=${fetchedParent != null} " +
                "task=${if (task != null) "recent" else "pending"}"
        )
        return detail.withTaskConversationContext(parent = fetchedParent, task = task, taskPending = task == null)
    }

    /**
     * Task v2: the header title of a task conversation (`#channel:#7 title`), from the task row in
     * `GET /api/tasks/channel/:parentChannelId`. A result fetched within
     * [taskConversationTaskReuseMillis] is reused, and overlapping calls share one request.
     * `null` when the task cannot be read or no load of this conversation has named its task yet.
     */
    override suspend fun loadTaskConversationTitle(conversationChannelId: ChannelId): String? {
        val context = currentContext() ?: return null
        val serverId = context.server.id
        // Only a ref a load of this conversation already read: fetching it here would race the
        // load's own `GET /channels/:id`. The store asks again once the load commits.
        val ref = recentTaskConversationRef(serverId, conversationChannelId) ?: return null
        val key = taskConversationContextKey(serverId, ref)
        val priority = DataRequestPriority.Visible
        val task =
            recentTaskConversationTask(key)
                ?: taskConversationTaskFlights.run(key, priority) {
                    fetchTaskConversationTask(ref, priority, serverId)
                }?.also { fetched -> recordRecentTaskConversationTask(key, ref, fetched) }
                ?: return null
        val parent =
            recentTaskConversationParent(key)
                ?: taskConversationParentFlights.run(key, priority) {
                    loadConversationDetail(ref.parentChannelId, priority, serverId)
                        ?.takeUnless { it.kind == ConversationKind.Task }
                }
        return taskConversationDisplayTitle(parent = parent, task = task)
    }

    private suspend fun fetchTaskConversationTask(
        taskConversation: TaskConversationChannelRef,
        priority: DataRequestPriority,
        serverId: ServerId,
    ): TaskSummary? {
        val response =
            try {
                networkClient.request(
                    priority = priority,
                    path = "tasks/channel/${taskConversation.parentChannelId.value}",
                    serverIdOverride = serverId,
                )
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                throw cancellation
            } catch (exception: Exception) {
                null
            }
        val task =
            response
                ?.takeIf { it.isSuccessful }
                ?.bodyText
                ?.let { body -> parseSharedServerTasksPayload(body, warningLogger) }
                ?.tasks
                ?.firstOrNull { it.id == taskConversation.taskId }
        warningLogger(
            "task_conversation_task channelId=${taskConversation.conversationChannelId.value} " +
                "taskId=${taskConversation.taskId.value} task=${task != null}"
        )
        return task
    }

    private suspend fun taskConversationContextKey(
        serverId: ServerId,
        taskConversation: TaskConversationChannelRef,
    ): TaskConversationContextFlightKey =
        TaskConversationContextFlightKey(
            principalId = sessionStore.readSession()?.user?.id.orEmpty(),
            serverId = serverId.value,
            conversationChannelId = taskConversation.conversationChannelId.value,
            parentChannelId = taskConversation.parentChannelId.value,
            taskId = taskConversation.taskId.value,
        )

    private suspend fun recentTaskConversationRef(
        serverId: ServerId,
        conversationChannelId: ChannelId,
    ): TaskConversationChannelRef? {
        val principalId = sessionStore.readSession()?.user?.id.orEmpty()
        return synchronized(recentTaskConversationsLock) {
            recentTaskConversations.entries
                .firstOrNull { (key, _) ->
                    key.principalId == principalId &&
                        key.serverId == serverId.value &&
                        key.conversationChannelId == conversationChannelId.value
                }
                ?.value
                ?.ref
        }
    }

    private fun recentTaskConversationParent(key: TaskConversationContextFlightKey): ConversationSummary? =
        synchronized(recentTaskConversationsLock) { recentTaskConversations[key]?.parent }

    private fun recentTaskConversationTask(key: TaskConversationContextFlightKey): TaskSummary? =
        synchronized(recentTaskConversationsLock) {
            val recent = recentTaskConversations[key] ?: return@synchronized null
            val fetchedAt = recent.taskFetchedAt ?: return@synchronized null
            recent.task.takeIf { fetchedAt.elapsedNow().inWholeMilliseconds < taskConversationTaskReuseMillis }
        }

    private fun recordRecentTaskConversation(
        key: TaskConversationContextFlightKey,
        ref: TaskConversationChannelRef,
        parent: ConversationSummary?,
    ) {
        updateRecentTaskConversation(key, ref) { it.copy(parent = parent ?: it.parent) }
    }

    private fun recordRecentTaskConversationTask(
        key: TaskConversationContextFlightKey,
        ref: TaskConversationChannelRef,
        task: TaskSummary,
    ) {
        updateRecentTaskConversation(key, ref) {
            it.copy(task = task, taskFetchedAt = taskConversationTimeSource.markNow())
        }
    }

    private fun updateRecentTaskConversation(
        key: TaskConversationContextFlightKey,
        ref: TaskConversationChannelRef,
        update: (RecentTaskConversation) -> RecentTaskConversation,
    ) {
        synchronized(recentTaskConversationsLock) {
            val previous = recentTaskConversations.remove(key) ?: RecentTaskConversation(ref)
            recentTaskConversations[key] = update(previous)
            while (recentTaskConversations.size > RECENT_TASK_CONVERSATIONS_LIMIT) {
                recentTaskConversations.remove(recentTaskConversations.keys.first())
            }
        }
    }

    override suspend fun loadOlderMessages(
        threadId: ThreadId,
        beforeSeq: Long,
        limit: Int
    ): DataResult<ThreadSnapshot> {
        val context = currentContext() ?: return authRequired()
        val messageLimit = limit.coerceAtLeast(1)
        return loadChannelMessages(
            context = context,
            threadId = threadId,
            messageLimit = messageLimit,
            block = {
                networkClient.channelMessages(
                    DataRequestPriority.Visible,
                    ChannelId(threadId.value),
                    messageLimit,
                    beforeSeq = beforeSeq,
                    serverIdOverride = context.server.id,
                )
            },
            source = "messages_channel_older",
            includeChannelSummaries = false,
            captureRawMessagePage = true,
        )
    }

    override suspend fun loadLatestMessages(
        threadId: ThreadId,
        limit: Int
    ): DataResult<ThreadSnapshot> {
        val context = currentContext() ?: return authRequired()
        val messageLimit = limit.coerceAtLeast(1)
        return loadChannelMessages(
            context = context,
            threadId = threadId,
            messageLimit = messageLimit,
            block = {
                networkClient.channelMessages(
                    DataRequestPriority.Visible,
                    ChannelId(threadId.value),
                    messageLimit,
                    serverIdOverride = context.server.id,
                )
            },
            source = "messages_channel_latest",
            includeChannelSummaries = false,
            captureRawMessagePage = true,
        )
    }

    override suspend fun loadNewerMessages(
        threadId: ThreadId,
        afterSeq: Long,
        limit: Int
    ): DataResult<ThreadSnapshot> {
        val context = currentContext() ?: return authRequired()
        val messageLimit = limit.coerceAtLeast(1)
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.channelMessages(
                    DataRequestPriority.Visible,
                    ChannelId(threadId.value),
                    messageLimit,
                    afterSeq = afterSeq,
                    serverIdOverride = context.server.id,
                )
            },
            emptyWhen = { it.messages.isEmpty() },
            source = "messages_channel_newer",
            mapper = { bodyText ->
                val payload = parseSharedChannelMessages(bodyText, threadId, warningLogger).requireReadable("messages_channel_newer")
                buildSharedThreadSnapshot(
                    payload = payload,
                    threadId = threadId,
                    // Server rows, not rows kept: a skipped row must not stop "load newer" early.
                    canLoadMoreAfter = payload.rawMessageCount >= messageLimit,
                    diagnostics = warningLogger,
                ).copy(rawMessagePage = rawMessagePageWitness(bodyText, messageLimit))
            }
        )
    }

    override suspend fun syncNewerMessages(
        threadId: ThreadId,
        sinceSeq: Long,
        limit: Int
    ): DataResult<ThreadSnapshot> {
        val context = currentContext() ?: return authRequired()
        val messageLimit = limit.coerceAtLeast(1)
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.messageSync(
                    DataRequestPriority.Visible,
                    sinceSeq = sinceSeq,
                    limit = messageLimit,
                    channelId = ChannelId(threadId.value),
                    serverIdOverride = context.server.id,
                )
            },
            emptyWhen = { it.messages.isEmpty() },
            source = "messages_sync",
            mapper = { bodyText ->
                val payload = parseSharedSyncMessages(bodyText, threadId, warningLogger).requireReadable("messages_sync")
                buildSharedThreadSnapshot(
                    payload = payload,
                    threadId = threadId,
                    // Server rows, not rows kept: a skipped row must not stop "load newer" early.
                    canLoadMoreAfter = payload.rawMessageCount >= messageLimit,
                    diagnostics = warningLogger,
                )
            }
        )
    }

    override suspend fun getChannelThreads(
        channelId: ChannelId,
        limit: Int
    ): DataResult<ThreadListSnapshot> {
        val context = currentContext() ?: return authRequired()
        return executeConversation(
            emptyReason = EmptyReason.NoInboxItems,
            block = {
                networkClient.channelThreads(
                    DataRequestPriority.Visible,
                    channelId,
                    limit,
                    serverIdOverride = context.server.id,
                    parseDispatcher = parseDispatcher,
                )
            },
            emptyWhen = { it.threads.isEmpty() },
            source = "channel_threads",
            mapper = { bodyText -> parseChannelThreadListSnapshotFromBody(bodyText, context) }
        )
    }

    override suspend fun getFollowedThreads(
        serverId: ServerId,
        limit: Int
    ): DataResult<ThreadListSnapshot> {
        val context = sessionStore.readSession()?.toNetworkServerContext(serverId) ?: return authRequired()
        return executeConversation(
            emptyReason = EmptyReason.NoInboxItems,
            block = { networkClient.followedThreadsWithRwOverloadRetry(DataRequestPriority.Visible, limit, context.server.id) },
            emptyWhen = { it.threads.isEmpty() },
            source = "followed_threads",
            markStale = { snapshot, reason, retryAfter, ageMillis ->
                snapshot.copy(
                    staleReason = reason,
                    staleRetryAfterMillis = retryAfter,
                    staleAgeMillis = ageMillis,
                )
            },
            mapper = { bodyText -> parseFollowedThreadListSnapshotFromBody(bodyText, context) }
        )
    }

    override suspend fun getUnreadFollowedThreads(
        serverId: ServerId,
        limit: Int
    ): DataResult<ThreadListSnapshot> {
        val context = sessionStore.readSession()?.toNetworkServerContext(serverId) ?: return authRequired()
        return executeConversation(
            emptyReason = EmptyReason.NoInboxItems,
            block = {
                networkClient.followedThreadsWithRwOverloadRetry(DataRequestPriority.Visible, limit, context.server.id, unreadOnly = true)
            },
            emptyWhen = { it.threads.isEmpty() },
            source = "followed_threads_unread",
            markStale = { snapshot, reason, retryAfter, ageMillis ->
                snapshot.copy(
                    staleReason = reason,
                    staleRetryAfterMillis = retryAfter,
                    staleAgeMillis = ageMillis,
                )
            },
            mapper = { bodyText -> parseFollowedThreadListSnapshotFromBody(bodyText, context) }
        )
    }

    override suspend fun createOrOpenThread(
        channelId: ChannelId,
        parentMessageId: MessageId
    ): DataResult<ThreadActionResult> {
        val context = currentContext() ?: return authRequired()
        return threadAction(
            fallbackThreadChannelId = null,
            fallbackParentMessageId = parentMessageId,
            source = "thread_create_or_open"
        ) {
            networkClient.createOrOpenThread(
                DataRequestPriority.Foreground,
                channelId,
                parentMessageId.toParentMessageThreadBody(),
                serverIdOverride = context.server.id,
            )
        }
    }

    override suspend fun followThread(parentMessageId: MessageId): DataResult<ThreadActionResult> =
        threadAction(
            fallbackThreadChannelId = null,
            fallbackParentMessageId = parentMessageId,
            source = "thread_follow_parent"
        ) {
            networkClient.followThread(DataRequestPriority.Foreground, parentMessageId.toParentMessageThreadBody())
        }

    override suspend fun unfollowThread(threadChannelId: ChannelId): DataResult<ThreadActionResult> {
        val serverId = currentContext()?.server?.id
        val result =
            threadAction(threadChannelId, source = "thread_unfollow") {
                networkClient.unfollowThread(DataRequestPriority.Foreground, threadChannelId.toThreadActionBody())
            }
        if (serverId != null && (result is DataResult.Content || result is DataResult.Empty)) {
            onThreadUnfollowed?.invoke(serverId, threadChannelId)
        }
        return result
    }

    override suspend fun followTaskConversation(conversationChannelId: ChannelId): DataResult<ThreadActionResult> =
        threadAction(conversationChannelId, source = "task_conversation_follow") {
            networkClient.followThread(DataRequestPriority.Foreground, conversationChannelId.toThreadActionBody())
        }

    override suspend fun loadTaskConversationRef(conversationChannelId: ChannelId): DataResult<TaskConversationChannelRef> {
        val context = currentContext() ?: return authRequired()
        // A task conversation's parent channel and task never change; reuse a ref this process read.
        recentTaskConversationRef(context.server.id, conversationChannelId)?.let { return DataResult.Content(it) }
        val flightKey =
            Triple(sessionStore.readSession()?.user?.id.orEmpty(), context.server.id.value, conversationChannelId.value)
        return taskConversationRefFlights.run(flightKey, DataRequestPriority.Visible) {
            fetchTaskConversationRef(context.server.id, conversationChannelId)
        }
    }

    private suspend fun fetchTaskConversationRef(
        serverId: ServerId,
        conversationChannelId: ChannelId,
    ): DataResult<TaskConversationChannelRef> {
        val response =
            try {
                networkClient.request(
                    priority = DataRequestPriority.Visible,
                    path = "channels/${conversationChannelId.value}",
                    serverIdOverride = serverId,
                )
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                throw cancellation
            } catch (exception: Exception) {
                return DataResult.Error(ScreenError(code = "task_conversation_ref_network", retryable = true, traceId = null))
            }
        if (!response.isSuccessful) {
            val envelope = response.parseHttpErrorEnvelope()
            return DataResult.Error(
                ScreenError(
                    code = "task_conversation_ref_${response.code}",
                    retryable = response.code >= 500,
                    serverMessage = envelope?.serverMessage,
                    serverCode = envelope?.serverCode,
                    traceId = response.traceId,
                )
            )
        }
        val ref = parseTaskConversationChannelDetail(response.bodyText.orEmpty())
        warningLogger(
            "task_conversation_ref channelId=${conversationChannelId.value} " +
                "resolved=${ref != null}"
        )
        ref?.let { updateRecentTaskConversation(taskConversationContextKey(serverId, it), it) { recent -> recent } }
        return ref?.let { DataResult.Content(it) } ?: DataResult.Empty(EmptyReason.NoMessages)
    }

    override suspend fun markThreadDone(
        threadChannelId: ChannelId,
        frontier: InboxDoneFrontier
    ): DataResult<ThreadActionResult> =
        threadAction(threadChannelId, source = "thread_done") {
            networkClient.markThreadDone(DataRequestPriority.Foreground, threadChannelId.toThreadDoneBody(frontier))
        }

    override suspend fun markThreadDone(
        serverId: ServerId?,
        threadChannelId: ChannelId,
        frontier: InboxDoneFrontier,
    ): DataResult<ThreadActionResult> {
        if (serverId == null) return markThreadDone(threadChannelId, frontier)
        // The thread's own server, which must be one of the signed-in account's.
        val context = sessionStore.readSession()?.toNetworkServerContext(serverId) ?: return authRequired()
        return threadAction(
            fallbackThreadChannelId = threadChannelId,
            fallbackParentMessageId = null,
            source = "thread_done",
            requireSelectedServer = false,
        ) {
            networkClient.markThreadDone(
                DataRequestPriority.Foreground,
                threadChannelId.toThreadDoneBody(frontier),
                context.server.id,
            )
        }
    }

    override suspend fun markThreadUndone(threadChannelId: ChannelId): DataResult<ThreadActionResult> =
        threadAction(threadChannelId, source = "thread_undone") {
            networkClient.markThreadUndone(DataRequestPriority.Foreground, threadChannelId.toThreadActionBody())
        }

    override suspend fun uploadAttachments(request: AttachmentUploadRequest): DataResult<AttachmentUploadResult> =
        uploadAttachmentsInternal(request, onProgress = null)

    override suspend fun uploadAttachmentsWithProgress(
        request: AttachmentUploadRequest,
        onProgress: (build.raft.app.network.RaftWireTransferProgress) -> Unit
    ): DataResult<AttachmentUploadResult> =
        uploadAttachmentsInternal(request, onProgress)

    private suspend fun uploadAttachmentsInternal(
        request: AttachmentUploadRequest,
        onProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?
    ): DataResult<AttachmentUploadResult> {
        currentContext() ?: return authRequired()
        if (request.files.isEmpty()) return DataResult.Empty(EmptyReason.NoMessages)
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                val files = request.files.map { it.toMultipartFile() }
                val videoEncodingClient = networkClient as? VideoEncodingAttachmentNetworkClient
                val progressive = networkClient as? ProgressiveAttachmentNetworkClient
                if (request.videoEncoding != null && videoEncodingClient != null) {
                    videoEncodingClient.uploadAttachmentsWithVideoEncoding(
                        priority = DataRequestPriority.Foreground,
                        channelId = request.channelId,
                        files = files,
                        videoEncoding = request.videoEncoding,
                        onProgress = onProgress,
                    )
                } else if (onProgress != null && progressive != null) {
                    progressive.uploadAttachmentsWithProgress(
                        priority = DataRequestPriority.Foreground,
                        channelId = request.channelId,
                        files = files,
                        onProgress = onProgress
                    )
                } else {
                    networkClient.uploadAttachments(
                        priority = DataRequestPriority.Foreground,
                        channelId = request.channelId,
                        files = files
                    )
                }
            },
            source = "attachments_upload",
            mapper = { bodyText -> parseSharedAttachmentUploadResult(bodyText) },
            emptyWhen = { it.attachments.isEmpty() }
        )
    }

    @RaftCoreInternalApi suspend fun uploadAttachmentsBound(
        request: AttachmentUploadRequest,
        expectedAuthority: RaftExpectedAuthBinding
    ): DataResult<AttachmentUploadResult> {
        val context = currentContext() ?: return authRequired()
        if (
            !context.session.matchesExpectedAuthorityForRequest(
                expected = expectedAuthority,
                effectiveServerId = context.server.id.value,
                effectiveEnvironmentId = routeEnvironmentIdProvider?.invoke(),
            )
        ) {
            return DataResult.Error(ScreenError("external_share_authority_changed", retryable = true, traceId = null))
        }
        if (request.files.isEmpty()) return DataResult.Empty(EmptyReason.NoMessages)
        val boundNetwork = networkClient as? AuthorityBoundRaftNetworkClient
            ?: return DataResult.Error(ScreenError("attachment_upload_authority_binding_unsupported", retryable = false, traceId = null))
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                boundNetwork.uploadAttachmentsBound(
                    priority = DataRequestPriority.Foreground,
                    channelId = request.channelId,
                    files = request.files.map { it.toMultipartFile() },
                    expectedAuthority = expectedAuthority
                )
            },
            source = "attachments_upload_bound",
            mapper = { bodyText -> parseSharedAttachmentUploadResult(bodyText) },
            emptyWhen = { it.attachments.isEmpty() }
        )
    }

    override suspend fun getAttachmentOpenTarget(attachmentId: AttachmentId): DataResult<AttachmentOpenTarget> {
        currentContext() ?: return authRequired()
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = { networkClient.attachmentUrl(DataRequestPriority.Foreground, attachmentId) },
            source = "attachment_open_url",
            mapper = { bodyText ->
                parseSharedAttachmentOpenTarget(bodyText, attachmentId)
                    ?: throw IllegalStateException("Attachment URL response missing target")
            },
            emptyWhen = { it.url.isBlank() }
        )
    }

    override suspend fun getChannelFiles(
        channelId: ChannelId,
        limit: Int,
        cursor: String?
    ): DataResult<ChannelFilesSnapshot> = getChannelFiles(channelId, limit, cursor, DataRequestPriority.Visible)

    override suspend fun getChannelFiles(
        channelId: ChannelId,
        limit: Int,
        cursor: String?,
        priority: DataRequestPriority
    ): DataResult<ChannelFilesSnapshot> {
        currentContext() ?: return authRequired()
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = { networkClient.channelFiles(priority, channelId, limit, cursor) },
            source = "channel_files",
            mapper = { bodyText -> parseSharedChannelFilesSnapshot(bodyText, channelId) },
            emptyWhen = { it.items.isEmpty() }
        )
    }

    override suspend fun sendMessage(
        channelId: ChannelId,
        body: String,
        attachmentIds: List<AttachmentId>,
        asTask: Boolean,
        randomId: String?
    ): DataResult<SendMessageResult> {
        val context = currentContext() ?: return authRequired()
        if (body.isBlank() && attachmentIds.isEmpty()) return DataResult.Empty(EmptyReason.NoMessages)
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                val normalizedRandomId = randomId?.takeIf { it.isNotBlank() }
                networkClient.sendMessage(
                    priority = DataRequestPriority.Foreground,
                    bodyText =
                        buildSharedThreadSendMessageBody(
                            channelId = channelId.value,
                            body = body,
                            attachmentIds = attachmentIds.map { it.value },
                            asTask = asTask,
                            randomId = normalizedRandomId
                        ),
                    idempotent = normalizedRandomId != null,
                )
            },
            source = "messages_send",
            mapper = { bodyText ->
                val fallbackThreadId = topLevelThreadId(channelId)
                val sentPayload = parseSharedSentMessagePayload(bodyText, fallbackThreadId, warningLogger)
                if (sentPayload.projectionRejected) {
                    error("sent message projection rejected")
                }
                val message =
                    sentPayload.message
                        ?: Message(
                            id = MessageId("message-sent"),
                            threadId = fallbackThreadId,
                            channelId = channelId,
                            author = context.session.user.toMemberProfile(),
                            timestampLabel = "",
                            body = body,
                            deliveryState = MessageDeliveryState.Sent
                        )
                SendMessageResult(
                    message,
                    pendingMentionActions = sentPayload.pendingMentionActions,
                    unresolvedMentionHandles = sentPayload.unresolvedMentionHandles,
                    deliveryWarnings = sentPayload.deliveryWarnings,
                )
            }
        )
    }

    override suspend fun executePendingMentionActions(
        action: String,
        resolutionIds: List<String>
    ): DataResult<List<PendingMentionActionExecuteResult>> {
        currentContext() ?: return authRequired()
        val normalizedAction =
            when (action.trim().lowercase()) {
                "invite", "add" -> "invite"
                "notify", "notify_only" -> "notify"
                else -> return DataResult.Error(ScreenError(code = "mention_action_unsupported", retryable = false, traceId = null))
            }
        val normalizedResolutionIds = resolutionIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (normalizedResolutionIds.isEmpty()) return DataResult.Empty(EmptyReason.NoMessages)
        return executeConversation(
            emptyReason = EmptyReason.NoMessages,
            block = {
                networkClient.executePendingMentionActions(
                    DataRequestPriority.Foreground,
                    buildPendingMentionActionExecuteBody(
                        action = normalizedAction,
                        resolutionIds = normalizedResolutionIds
                    )
                )
            },
            source = "mention_actions_execute",
            mapper = { bodyText ->
                parsePendingMentionActionExecuteResults(bodyText)
            },
            emptyWhen = { it.isEmpty() }
        )
    }

    private suspend fun loadReplyThread(
        context: NetworkServerContext,
        parentChannelId: ChannelId,
        parentMessageId: MessageId,
        messageLimit: Int,
        priority: DataRequestPriority,
        source: String = "messages_channel_reply_thread",
        /** Task #14b: carry the reply page's raw `messages` array for the prewarm's durable write. */
        captureRawMessagePage: Boolean = false
    ): DataResult<ThreadSnapshot> = coroutineScope {
        val loadStartedAt = TimeSource.Monotonic.markNow()
        warningLogger(
            "reply_thread_load_start source=$source parentChannelId=${parentChannelId.value} " +
                "parentMessageId=${parentMessageId.value} messageLimit=$messageLimit"
        )
        val createOrOpen =
            threadAction(
                fallbackThreadChannelId = null,
                fallbackParentMessageId = parentMessageId,
                source = "thread_create_or_open"
            ) {
                networkClient.createOrOpenThread(
                    priority,
                    parentChannelId,
                    parentMessageId.toParentMessageThreadBody(),
                    serverIdOverride = context.server.id,
                )
            }
        if (createOrOpen !is DataResult.Content) {
            warningLogger(
                "reply_thread_load_result source=$source " +
                    "result=${createOrOpen.conversationDiagnosticsResult()} " +
                    "parentChannelId=${parentChannelId.value} parentMessageId=${parentMessageId.value} " +
                    "durationMs=${loadStartedAt.elapsedNow().inWholeMilliseconds}"
            )
            return@coroutineScope when (createOrOpen) {
                is DataResult.Empty -> createOrOpen
                is DataResult.Error -> createOrOpen
                is DataResult.NoPermission -> createOrOpen
                is DataResult.Content -> error("unreachable reply thread create/open content branch")
            }
        }
        val resolvedThreadChannelId = createOrOpen.data.threadChannelId
        val detailDeferred =
            async {
                loadConversationDetail(
                    channelId = parentChannelId,
                    priority = priority,
                    serverId = context.server.id,
                )
            }
        var rawMessagePage = RawMessagePageWitness.None
        val messagesResult =
            executeConversation(
                emptyReason = EmptyReason.NoMessages,
                block = {
                    networkClient.channelMessages(
                        priority,
                        resolvedThreadChannelId,
                        messageLimit,
                        serverIdOverride = context.server.id,
                    )
                },
                emptyWhen = { it.messages.isEmpty() },
                source = source,
                mapper = { bodyText ->
                    if (captureRawMessagePage) rawMessagePage = rawMessagePageWitness(bodyText, messageLimit)
                    parseSharedChannelMessages(
                        bodyText,
                        ThreadId(resolvedThreadChannelId.value),
                        warningLogger,
                    ).requireReadable(source).also { page ->
                        RaftHiddenHistoryStore.record(resolvedThreadChannelId.value, page.historyLimited, page.hiddenHistory)
                    }
                }
            )
        val rawMessages: List<Message> =
            (messagesResult as? DataResult.Content)?.data?.messages.orEmpty()
        val serverRowCount = (messagesResult as? DataResult.Content)?.data?.rawMessageCount ?: rawMessages.size
        val snapshot =
            buildSharedThreadSnapshot(
                payload = SharedMessagesPayload(
                    messages = rawMessages,
                    hasOlder = (messagesResult as? DataResult.Content)?.data?.hasOlder ?: false,
                    hasNewer = (messagesResult as? DataResult.Content)?.data?.hasNewer ?: false,
                    // The server answers for the thread's root channel: a thread in an archived
                    // channel is archived too (channelService.getChannelArchiveState).
                    channelArchived = (messagesResult as? DataResult.Content)?.data?.channelArchived ?: false,
                    rawMessageCount = serverRowCount,
                ),
                threadId = ThreadId(resolvedThreadChannelId.value),
                canLoadMoreBefore = serverRowCount >= messageLimit,
                diagnostics = warningLogger,
            ).withReplyThreadConversation(
                parentChannelId = parentChannelId,
                parentMessageId = parentMessageId,
                streamChannelId = resolvedThreadChannelId
            ).withConversationDetail(
                detail = detailDeferred.await(),
                canonicalReplyThread = true,
            ).copy(
                rawMessagePage = rawMessagePage,
                // The open answer names the thread's total; the reply page below it is one window of it.
                replyThreadReplyCount = createOrOpen.data.replyCount.coerceAtLeast(0),
            )
        warningLogger(
            "reply_thread_load_result source=$source " +
                "result=${messagesResult.conversationDiagnosticsResult()} " +
                "messages=${rawMessages.size} tasks=${snapshot.tasks.size} " +
                "resolvedThreadChannelId=${resolvedThreadChannelId.value} " +
                "durationMs=${loadStartedAt.elapsedNow().inWholeMilliseconds}"
        )
        when {
            messagesResult is DataResult.Content -> DataResult.Content(snapshot)
            messagesResult is DataResult.Empty &&
                messagesResult.reason == EmptyReason.NoMessages -> DataResult.Content(snapshot)
            else -> messagesResult as DataResult<ThreadSnapshot>
        }
    }

    private suspend fun loadChannelMessages(
        context: NetworkServerContext,
        threadId: ThreadId,
        messageLimit: Int,
        block: suspend () -> HomeNetworkResponse,
        source: String,
        includeChannelSummaries: Boolean = false,
        includeFollowedSummaries: Boolean = false,
        hydrateConversationDetail: Boolean = false,
        /** Task #168: only the older-page and gap catch-up fetches carry the raw page to the durable writer. */
        captureRawMessagePage: Boolean = false,
    ): DataResult<ThreadSnapshot> = coroutineScope {
        val loadStartedAt = TimeSource.Monotonic.markNow()
        warningLogger(
            "thread_load_start source=$source threadId=${threadId.value} " +
                "messageLimit=$messageLimit includeChannelSummaries=$includeChannelSummaries " +
                "includeFollowedSummaries=$includeFollowedSummaries"
        )
        val messagesDeferred =
            async {
                val branchStartedAt = TimeSource.Monotonic.markNow()
                val result = executeConversation(
                    emptyReason = EmptyReason.NoMessages,
                    block = block,
                    emptyWhen = { it.messages.isEmpty() },
                    source = source,
                    mapper = { bodyText ->
                        val payload = parseSharedChannelMessages(bodyText, threadId, warningLogger).requireReadable(source)
                        // Latest and older pages only (no `after` cursor): what the Free window hides.
                        RaftHiddenHistoryStore.record(threadId.value, payload.historyLimited, payload.hiddenHistory)
                        buildSharedThreadSnapshot(
                            payload = payload,
                            threadId = threadId,
                            // Server rows, not rows kept: a skipped row must not stop "load older" early.
                            canLoadMoreBefore = payload.rawMessageCount >= messageLimit,
                            diagnostics = warningLogger,
                        ).let { snapshot ->
                            if (captureRawMessagePage) {
                                snapshot.copy(rawMessagePage = rawMessagePageWitness(bodyText, messageLimit))
                            } else {
                                snapshot
                            }
                        }
                    }
                )
                warningLogger(
                    "thread_load_branch source=$source branch=messages " +
                        "result=${result.conversationDiagnosticsResult()} " +
                        "messages=${(result as? DataResult.Content)?.data?.messages?.size ?: 0} " +
                        "tasks=${(result as? DataResult.Content)?.data?.tasks?.size ?: 0} " +
                        "durationMs=${branchStartedAt.elapsedNow().inWholeMilliseconds}"
                )
                result
            }
        val conversationDetailDeferred =
            if (hydrateConversationDetail) {
                async {
                    loadConversationDetailWithReadSeq(
                        channelId = ChannelId(threadId.value),
                        priority = DataRequestPriority.Foreground,
                        serverId = context.server.id,
                    )
                }
            } else {
                null
            }
        val messagesResult = messagesDeferred.await()
        val visibleParentMessageIds =
            (messagesResult as? DataResult.Content)
                ?.data
                ?.messages
                ?.map { it.id }
                .orEmpty()
        val embeddedSummariesAvailable =
            (messagesResult as? DataResult.Content)
                ?.data
                ?.replySummariesAuthority == ThreadReplySummariesAuthority.Embedded
        val shouldFetchTargetedSummaries = includeChannelSummaries
        val threadSummariesDeferred =
            if (shouldFetchTargetedSummaries && visibleParentMessageIds.isNotEmpty()) {
                async {
                    val branchStartedAt = TimeSource.Monotonic.markNow()
                    val result = executeConversation(
                        emptyReason = EmptyReason.NoInboxItems,
                        block = {
                            networkClient.channelThreads(
                                priority = DataRequestPriority.Visible,
                                channelId = ChannelId(threadId.value),
                                parentMessageIds = visibleParentMessageIds,
                                serverIdOverride = context.server.id,
                                parseDispatcher = parseDispatcher,
                            )
                        },
                        emptyWhen = { false },
                        source = "${source}_thread_summaries",
                        mapper = { bodyText -> parseChannelThreadListSnapshotFromBody(bodyText, context) }
                    )
                    warningLogger(
                        "thread_load_branch source=$source branch=channel_thread_summaries " +
                            "result=${result.conversationDiagnosticsResult()} " +
                            "parentMessageIds=${visibleParentMessageIds.size} " +
                            "threads=${(result as? DataResult.Content)?.data?.threads?.size ?: 0} " +
                            "durationMs=${branchStartedAt.elapsedNow().inWholeMilliseconds}"
                    )
                    result
                }
            } else {
                val reason =
                    when {
                        visibleParentMessageIds.isEmpty() -> "no_visible_messages"
                        embeddedSummariesAvailable -> "embedded"
                        else -> "disabled"
                    }
                warningLogger(
                    "thread_load_branch source=$source branch=channel_thread_summaries " +
                        "result=skipped:$reason parentMessageIds=${visibleParentMessageIds.size} threads=0 durationMs=0"
                )
                null
            }
        val followedSummariesDeferred =
            if (includeFollowedSummaries) {
                async {
                    val branchStartedAt = TimeSource.Monotonic.markNow()
                    val result = executeConversation(
                        emptyReason = EmptyReason.NoInboxItems,
                        block = {
                            networkClient.followedThreads(
                                DataRequestPriority.Visible,
                                MESSAGE_PAGE_LIMIT,
                                context.server.id,
                            )
                        },
                        emptyWhen = { false },
                        source = "${source}_followed_summaries",
                        mapper = { bodyText -> parseFollowedThreadListSnapshotFromBody(bodyText, context) }
                    )
                    warningLogger(
                        "thread_load_branch source=$source branch=followed_thread_summaries " +
                            "result=${result.conversationDiagnosticsResult()} " +
                            "threads=${(result as? DataResult.Content)?.data?.threads?.size ?: 0} " +
                            "durationMs=${branchStartedAt.elapsedNow().inWholeMilliseconds}"
                    )
                    result
                }
            } else {
                warningLogger(
                    "thread_load_branch source=$source branch=followed_thread_summaries " +
                        "result=skipped:disabled threads=0 durationMs=0"
                )
                null
            }
        val threadSummaries = threadSummariesDeferred?.await()
        val followedSummaries = followedSummariesDeferred?.await()
        val canonicalDetailLoaded = conversationDetailDeferred?.await()
        val canonicalDetail = canonicalDetailLoaded?.summary
        if (
            messagesResult is DataResult.Empty &&
            messagesResult.reason == EmptyReason.NoMessages &&
            canonicalDetail != null
        ) {
            warningLogger(
                "thread_load_result source=$source threadId=${threadId.value} " +
                    "result=content:canonical_empty messages=0 tasks=0 channelSummaries=0 " +
                    "followedSummaries=0 mergedSummaries=0 " +
                    "durationMs=${loadStartedAt.elapsedNow().inWholeMilliseconds}"
            )
            val emptyConversation =
                if (canonicalDetail.channelType.equals("thread", ignoreCase = true) ||
                    canonicalDetail.kind == ConversationKind.Thread
                ) {
                    buildDefaultConversation(threadId, canonicalDetail.name).copy(
                        kind = ConversationKind.Thread,
                        channelType = canonicalDetail.channelType,
                        subtitle = canonicalDetail.subtitle,
                        archived = canonicalDetail.archived,
                        channelCapabilities = canonicalDetail.channelCapabilities,
                        membershipKnown = false,
                    )
                } else {
                    canonicalDetail
                }
            DataResult.Content(
                ThreadSnapshot(
                    conversation = emptyConversation,
                    canonicalConversationDetail = canonicalDetail,
                    messages = emptyList(),
                    preReadMaxReadSeq =
                        canonicalDetailLoaded.serverMaxReadSeq?.let(::PreReadMaxReadSeqWitness)
                            ?: PreReadMaxReadSeqWitness.None,
                )
            )
        } else if (messagesResult !is DataResult.Content) {
            warningLogger(
                "thread_load_result source=$source threadId=${threadId.value} " +
                    "result=${messagesResult.conversationDiagnosticsResult()} messages=0 tasks=0 " +
                    "channelSummaries=${(threadSummaries as? DataResult.Content)?.data?.threads?.size ?: 0} " +
                    "followedSummaries=${(followedSummaries as? DataResult.Content)?.data?.threads?.size ?: 0} " +
                    "mergedSummaries=0 durationMs=${loadStartedAt.elapsedNow().inWholeMilliseconds}"
            )
            messagesResult
        } else {
            val messagesSnapshot =
                messagesResult.data.withConversationDetail(
                    detail = canonicalDetail,
                    canonicalReplyThread = false,
                    serverMaxReadSeq = canonicalDetailLoaded?.serverMaxReadSeq,
                )
            val channelThreads = if (threadSummaries is DataResult.Content) threadSummaries.data.threads else emptyList()
            val followedForChannel =
                if (followedSummaries is DataResult.Content) {
                    followedSummaries.data.threads.filter { it.parentChannelId?.value == threadId.value }
                } else {
                    emptyList()
                }
            val followedThreadKeys = followedForChannel.map { it.key }.toSet()
            val mergedThreads = (channelThreads + followedForChannel).distinctBy { it.key }
            warningLogger(
                "thread_load_result source=$source threadId=${threadId.value} " +
                    "result=${messagesResult.conversationDiagnosticsResult()} " +
                    "messages=${messagesResult.data.messages.size} tasks=${messagesResult.data.tasks.size} " +
                    "channelSummaries=${channelThreads.size} followedSummaries=${followedForChannel.size} " +
                    "mergedSummaries=${mergedThreads.size} " +
                    "durationMs=${loadStartedAt.elapsedNow().inWholeMilliseconds}"
            )
            if (threadSummaries is DataResult.Error && followedSummaries is DataResult.Error) {
                warningLogger(
                    "thread_summaries_error source=$source " +
                        "channel_code=${threadSummaries.error.code} " +
                        "followed_code=${followedSummaries.error.code}"
                )
                if (
                    messagesResult.data.replySummariesAuthority ==
                    ThreadReplySummariesAuthority.EmbeddedInvalid
                ) {
                    DataResult.Content(
                        messagesSnapshot.copy(
                            replySummariesAuthority = ThreadReplySummariesAuthority.Unavailable,
                        )
                    )
                } else {
                    DataResult.Content(messagesSnapshot)
                }
            } else {
                warningLogger(
                    "thread_summaries_loaded source=$source " +
                        "channel=${channelThreads.size} followed_filtered=${followedForChannel.size} " +
                        "merged=${mergedThreads.size} " +
                        "candidateIds=${mergedThreads.take(3).joinToString { t ->
                            "${t.channelId.value.take(8)}/" +
                                "${t.threadChannelId?.value?.take(8) ?: "null"}/" +
                                (t.parentMessageId?.value?.take(8) ?: "null")
                        }}"
                )
                val authority =
                    when {
                        threadSummaries is DataResult.Content -> ThreadReplySummariesAuthority.Targeted
                        messagesSnapshot.replySummariesAuthority == ThreadReplySummariesAuthority.Embedded ->
                            ThreadReplySummariesAuthority.Embedded
                        else -> ThreadReplySummariesAuthority.Unavailable
                    }
                val authoritativeThreads =
                    if (authority == ThreadReplySummariesAuthority.Targeted) {
                        mergedThreads
                    } else {
                        messagesSnapshot.replySummaries.threads
                    }
                val channelSummariesAuthoritative =
                    authority == ThreadReplySummariesAuthority.Targeted ||
                        authority == ThreadReplySummariesAuthority.Embedded
                val authoritativeChannelSummaryParentIds =
                    when (authority) {
                        ThreadReplySummariesAuthority.Targeted ->
                            channelThreads
                                .mapNotNull { it.parentMessageId?.value?.trim()?.takeIf(String::isNotEmpty) }
                                .toSet()
                        ThreadReplySummariesAuthority.Embedded ->
                            messagesSnapshot.replySummaries.threads
                                .mapNotNull { it.parentMessageId?.value?.trim()?.takeIf(String::isNotEmpty) }
                                .toSet()
                        ThreadReplySummariesAuthority.Unavailable,
                        ThreadReplySummariesAuthority.EmbeddedInvalid,
                        -> emptySet()
                    }
                DataResult.Content(
                    messagesSnapshot.withReplySummaries(
                        threads = authoritativeThreads,
                        followedThreadKeys = followedThreadKeys,
                        authority = authority,
                        channelSummariesAuthoritative = channelSummariesAuthoritative,
                        channelSummaryParentIds = authoritativeChannelSummaryParentIds,
                        logger = warningLogger,
                    )
                )
            }
        }
    }

    private suspend fun threadAction(
        threadChannelId: ChannelId,
        source: String,
        block: suspend () -> HomeNetworkResponse
    ): DataResult<ThreadActionResult> =
        threadAction(
            fallbackThreadChannelId = threadChannelId,
            fallbackParentMessageId = null,
            source = source,
            block = block
        )

    private suspend fun threadAction(
        fallbackThreadChannelId: ChannelId?,
        fallbackParentMessageId: MessageId?,
        source: String,
        requireSelectedServer: Boolean = true,
        block: suspend () -> HomeNetworkResponse
    ): DataResult<ThreadActionResult> {
        if (requireSelectedServer) currentContext() ?: return authRequired()
        return executeConversation(
            emptyReason = EmptyReason.NoInboxItems,
            block = block,
            source = source,
            mapper = { bodyText ->
                parseSharedThreadActionResult(
                    bodyText = bodyText,
                    fallbackThreadChannelId = fallbackThreadChannelId,
                    fallbackParentMessageId = fallbackParentMessageId
                ) ?: error("thread action response missing thread channel id")
            }
        )
    }

    private suspend fun <T> executeConversation(
        emptyReason: EmptyReason,
        block: suspend () -> HomeNetworkResponse,
        emptyWhen: (T) -> Boolean = { false },
        source: String? = null,
        bodyEventFields: ((String) -> String)? = null,
        markStale: ((T, RaftStaleReason, Long?, Long?) -> T)? = null,
        mapper: (String) -> T
    ): DataResult<T> =
        executeConversationWithDiagnostics(
            emptyReason = emptyReason,
            block = block,
            emptyWhen = emptyWhen,
            source = source,
            diagnosticsLogger = warningLogger,
            bodyEventFields = bodyEventFields,
            markStale = markStale,
            parseDispatcher = parseDispatcher,
            mapper = mapper
        )

    /**
     * Binary presigned PUTs intentionally have no JSON response body.  Treat any HTTP 2xx as
     * success, while preserving the normal conversation error mapping for every other status.
     * The signed URL is never included in the diagnostic source or error text.
     */
    private suspend fun executeAttachmentUploadUnit(
        source: String,
        block: suspend () -> HomeNetworkResponse,
    ): DataResult<Unit> {
        return try {
            val response = block()
            // If-None-Match:* returns 412 when the object is already present. Treat that as a
            // successful PUT so the caller can complete the same session instead of creating
            // another reservation.
            if (response.isSuccessful || response.code == 412) {
                warningLogger(
                    "conversation_binary_result source=$source code=${response.code} " +
                        "result=content"
                )
                DataResult.Content(Unit)
            } else {
                response.toConversationDataError()
            }
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            throw cancellation
        } catch (exception: Exception) {
            warningLogger(
                "conversation_binary_failed source=$source exception=${exception::class.simpleName}"
            )
            DataResult.Error(ScreenError(code = "network_request_failed", retryable = true, traceId = null))
        }
    }

    private suspend fun currentContext(): NetworkServerContext? {
        val session = sessionStore.readSession() ?: return null
        val routeServerId = routeServerIdProvider?.invoke()?.trim()?.takeIf { it.isNotEmpty() }
        val sessionServerId = session.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
        val selectedId = (routeServerId ?: sessionServerId)
            ?.takeIf { candidate ->
                session.servers.isEmpty() || session.servers.any { it.id.trim() == candidate }
            }
            ?: return null
        return session.toNetworkServerContext(ServerId(selectedId))
    }

    private companion object {
        const val MESSAGE_PAGE_LIMIT = 50
        const val FOLLOWED_SUMMARIES_JOIN_BUDGET_MILLIS = 1_500L
        const val TASK_CONVERSATION_TASK_REUSE_MILLIS = 30_000L
        const val RECENT_TASK_CONVERSATIONS_LIMIT = 32
        const val SYNC_PAGE_LIMIT = 200
    }
}

/**
 * Coalesces overlapping identical loads. A caller joins an in-flight load only when that load runs
 * at its own priority or a more urgent one, so a visible open never waits on a Background lane.
 * Nothing is cached after the flight ends; a cancelled owner lets its joiners load for themselves.
 */
private class PrioritySingleFlight<K : Any, V> {
    private class Flight<V>(val priority: DataRequestPriority, val result: CompletableDeferred<V>)

    private val lock = SynchronizedObject()
    private val flights = mutableMapOf<K, Flight<V>>()

    suspend fun run(key: K, priority: DataRequestPriority, load: suspend () -> V): V {
        var owned: Flight<V>? = null
        val joined =
            synchronized(lock) {
                flights[key]?.takeIf { it.priority.ordinal <= priority.ordinal }
                    ?: Flight<V>(priority, CompletableDeferred()).also { flight ->
                        flights[key] = flight
                        owned = flight
                    }
            }
        val flight = owned
        if (flight == null) {
            return try {
                joined.result.await()
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                currentCoroutineContext().ensureActive()
                load()
            }
        }
        return try {
            load().also(flight.result::complete)
        } catch (failure: Throwable) {
            flight.result.completeExceptionally(failure)
            throw failure
        } finally {
            synchronized(lock) {
                if (flights[key] === flight) flights.remove(key)
            }
        }
    }
}

private data class RecentTaskConversation(
    val ref: TaskConversationChannelRef,
    val parent: ConversationSummary? = null,
    val task: TaskSummary? = null,
    val taskFetchedAt: TimeMark? = null,
)

private data class TaskConversationContextFlightKey(
    val principalId: String,
    val serverId: String,
    val conversationChannelId: String,
    val parentChannelId: String,
    val taskId: String,
)

private data class NetworkServerContext(val session: StoredAuthSession, val server: build.raft.app.model.ServerSummary)

private fun StoredAuthSession.toNetworkServerContext(serverId: ServerId): NetworkServerContext? {
    val requestedId = serverId.value.trim().takeIf { it.isNotBlank() } ?: return null
    val server = servers.firstOrNull { it.id.trim() == requestedId }
        ?.toServerSummary()
        ?.let { summary ->
            // Keep the context's identity canonical even when a legacy persisted session carried
            // surrounding whitespace.  Every downstream request and owner key uses this value.
            summary.copy(id = ServerId(summary.id.value.trim()))
        }
        ?: return null
    return NetworkServerContext(session = this, server = server)
}

private fun parseFollowedThreadListSnapshotFromBody(
    bodyText: String,
    context: NetworkServerContext
): ThreadListSnapshot {
    val parsed =
        parseFollowedThreadListResponse(bodyText)
            ?: throw IllegalStateException("Thread list response missing threads")
    return ThreadListSnapshot(
        server = context.server,
        threads = parsed.items,
        totalCount = parsed.totalCount,
        hasMore = parsed.hasMore,
        nextOffset = parsed.nextOffset
    )
}

private fun parseChannelThreadListSnapshotFromBody(
    bodyText: String,
    context: NetworkServerContext
): ThreadListSnapshot {
    val parsed =
        parseChannelThreadSummaryRecord(bodyText)
            ?: throw IllegalStateException("Channel thread summary response missing record")
    return ThreadListSnapshot(
        server = context.server,
        threads = parsed.items,
        totalCount = parsed.totalCount,
        hasMore = parsed.hasMore,
        nextOffset = parsed.nextOffset
    )
}

private fun buildSharedThreadSnapshot(
    payload: SharedMessagesPayload,
    threadId: ThreadId,
    canLoadMoreBefore: Boolean = false,
    canLoadMoreAfter: Boolean = false,
    highlightedMessageId: MessageId? = null,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): ThreadSnapshot {
    val highlighted = highlightedMessageId?.let { id -> payload.messages.firstOrNull { it.id == id } }
    val baseConversation =
        buildDefaultConversation(threadId, threadId.value)
            .copy(archived = payload.channelArchived)
    val conversation =
        if (
            payload.canonicalTarget?.kind == RaftThreadSurfaceKind.ReplyThread &&
            payload.canonicalTarget.channelId != null &&
            payload.canonicalTarget.threadParentMessageId != null
        ) {
            baseConversation.copy(
                threadId = threadIdentity(payload.canonicalTarget.channelId, payload.canonicalTarget.threadParentMessageId),
                channelId = payload.canonicalTarget.channelId,
                thread =
                    ThreadConversation(
                        parentChannelId = payload.canonicalTarget.channelId,
                        parentMessageId = payload.canonicalTarget.threadParentMessageId,
                        streamChannelId = payload.canonicalTarget.threadChannelId,
                        parentChannelKind = baseConversation.channelType.normalizedThreadChannelKind()
                    ),
                kind = ConversationKind.Thread
            )
        } else if (highlighted != null) {
            baseConversation.withThreadAnchor(
                parentMessage = highlighted,
                streamChannelId = ChannelId(threadId.value)
            )
        } else {
            baseConversation
        }
    return ThreadSnapshot(
        conversation = conversation,
        messages = payload.messages,
        replySummaries = payload.threadSummaries,
        replySummariesAuthority = payload.replySummariesAuthority,
        parentMessage = highlighted,
        canLoadMoreBefore = canLoadMoreBefore,
        canLoadMoreAfter = canLoadMoreAfter,
        historyLimited = payload.historyLimited,
        highlightedMessageId = highlightedMessageId,
        rawMessageCount = payload.rawMessageCount,
    ).withReplySummaries(
        threads = payload.threadSummaries.threads,
        followedThreadKeys = payload.threadSummaries.followedThreadKeys,
        authority = payload.replySummariesAuthority,
        channelSummariesAuthoritative = payload.replySummariesAuthority == ThreadReplySummariesAuthority.Embedded,
        channelSummaryParentIds =
            if (payload.replySummariesAuthority == ThreadReplySummariesAuthority.Embedded) {
                payload.threadSummaries.threads
                    .mapNotNull { it.parentMessageId?.value?.trim()?.takeIf(String::isNotEmpty) }
                    .toSet()
            } else {
                emptySet()
            },
        logger = diagnostics,
    )
}

/**
 * Task #168: the raw `messages` array of a paging response, for the durable window extender. A
 * body that is not an object with a `messages` array yields no witness (nothing will be persisted);
 * the rendered snapshot is unaffected either way.
 */
@RaftCoreInternalApi fun rawMessagePageWitness(bodyText: String, requestedLimit: Int): RawMessagePageWitness {
    val root =
        runCatching { rawMessagePageJson.parseToJsonElement(bodyText) as? JsonObject }
            .getOrNull()
            ?: return RawMessagePageWitness.None
    val messages = root["messages"] as? JsonArray ?: return RawMessagePageWitness.None
    return RawMessagePageWitness(
        RawMessagePage(
            messages = messages,
            requestedLimit = requestedLimit,
            // Message storage Phase 1: carried for the coverage writer; nothing reads it yet.
            messageWindow = decodeChannelMessageWindow(root["messageWindow"]),
            historyLimited = (root["historyLimited"] as? JsonPrimitive)?.booleanOrNull ?: false,
            replyCountsByParentId = embeddedReplyCountsOrNull(root["threadSummariesByParentMessageId"]),
            context = rawMessageContextFieldsOrNull(root),
        ),
    )
}

/** Phase 2c: a `messages/context` response's own fields; `null` when it names no `channelId` (any other page). */
private fun rawMessageContextFieldsOrNull(root: JsonObject): RawMessageContextFields? {
    fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    val channelId = root.text("channelId") ?: return null
    val target = (root["canonicalTarget"] as? JsonObject)?.takeIf { target ->
        target.text("kind") == "thread" && target.text("threadChannelId") == channelId
    }
    return RawMessageContextFields(
        channelId = channelId,
        targetMessageId = root.text("targetMessageId"),
        hasOlder = (root["hasOlder"] as? JsonPrimitive)?.booleanOrNull ?: false,
        hasNewer = (root["hasNewer"] as? JsonPrimitive)?.booleanOrNull ?: false,
        threadParentChannelId = target?.text("channelId"),
        threadRootMessageId = target?.text("threadParentMessageId"),
    )
}

/**
 * Message storage Phase 2b: the reply counts a page embeds (`threadSummariesByParentMessageId`, the same record
 * `channels/{id}/threads` answers), keyed by parent message id. `null` = the page carried no record (an older server);
 * an entry without a usable count is left out (its row is then not stored).
 */
@RaftCoreInternalApi fun embeddedReplyCountsOrNull(element: JsonElement?): Map<String, Int>? {
    val record = element as? JsonObject ?: return null
    return record.entries.mapNotNull { (parentId, summary) ->
        val count = ((summary as? JsonObject)?.get("replyCount") as? JsonPrimitive)
            ?.takeIf { !it.isString }
            ?.content
            ?.toIntOrNull()
            ?.takeIf { it >= 0 }
            ?: return@mapNotNull null
        parentId to count
    }.toMap()
}

private val rawMessagePageJson = Json { ignoreUnknownKeys = true }

private fun ConversationSummary.normalizeSyntheticChannelMembership(): ConversationSummary =
    when {
        channelType.equals("thread", ignoreCase = true) ->
            copy(kind = ConversationKind.Thread, membershipKnown = false)
        channelType.equals(RaftTaskConversationChannelKind, ignoreCase = true) ->
            copy(kind = ConversationKind.Task, membershipKnown = false)
        else -> this
    }

private fun ThreadSnapshot.withConversationDetail(
    detail: ConversationSummary?,
    canonicalReplyThread: Boolean,
    serverMaxReadSeq: Long? = null,
): ThreadSnapshot {
    val nextPreReadMaxReadSeq =
        if (serverMaxReadSeq != null) PreReadMaxReadSeqWitness(serverMaxReadSeq) else preReadMaxReadSeq
    if (detail == null) {
        val base =
            if (canonicalReplyThread) {
                copy(
                    conversation =
                        conversation.copy(
                            kind = ConversationKind.Thread,
                            channelType = conversation.channelType ?: RaftThreadSurfaceKind.ReplyThread,
                            membershipKnown = false,
                        )
                )
            } else {
                this
            }
        return if (serverMaxReadSeq != null) base.copy(preReadMaxReadSeq = nextPreReadMaxReadSeq) else base
    }
    val snapshotChannelId = conversation.channelId?.value ?: return this
    val detailChannelId = detail.channelId?.value ?: return this
    if (snapshotChannelId != detailChannelId) return this
    val threadDetail = detail.channelType.equals("thread", ignoreCase = true) || detail.kind == ConversationKind.Thread
    if (canonicalReplyThread || threadDetail) {
        return copy(
            canonicalConversationDetail = detail,
            preReadMaxReadSeq = nextPreReadMaxReadSeq,
            conversation =
                conversation.copy(
                    kind = if (threadDetail) ConversationKind.Thread else conversation.kind,
                    channelType =
                        if (threadDetail) {
                            detail.channelType ?: conversation.channelType ?: RaftThreadSurfaceKind.ReplyThread
                        } else {
                            conversation.channelType
                        },
                    name = detail.name.takeIf { it.isNotBlank() } ?: conversation.name,
                    subtitle = conversation.subtitle ?: detail.subtitle,
                    // The parent channel's archive is the thread's (its replies are refused too).
                    archived = conversation.archived || detail.archived,
                    channelCapabilities = detail.channelCapabilities ?: conversation.channelCapabilities,
                    // A synthetic `type = "thread"` channel row never attests membership, even when
                    // `canonicalReplyThread` came from `messages/context` `canonicalTarget.kind == "thread"`.
                    membershipKnown = if (canonicalReplyThread && !threadDetail) conversation.membershipKnown else false,
                )
        )
    }
    return copy(
        canonicalConversationDetail = detail,
        preReadMaxReadSeq = nextPreReadMaxReadSeq,
        conversation =
            detail.copy(
                lastMessageId = conversation.lastMessageId ?: detail.lastMessageId,
                lastMessageSeq = conversation.lastMessageSeq ?: detail.lastMessageSeq,
                firstUnreadMessageId = conversation.firstUnreadMessageId ?: detail.firstUnreadMessageId
            )
    )
}

private fun buildDefaultConversation(threadId: ThreadId, name: String): ConversationSummary {
    val parentChannelId = threadId.parentChannelIdOrNull()
    val parentMessageId = threadId.parentMessageIdOrNull()
    return ConversationSummary(
        threadId = threadId,
        channelId = parentChannelId ?: ChannelId(threadId.value),
        thread =
            if (parentChannelId != null && parentMessageId != null) {
                ThreadConversation(
                    parentChannelId = parentChannelId,
                    parentMessageId = parentMessageId,
                    streamChannelId = null
                )
            } else {
                null
            },
        kind =
            if (parentChannelId != null && parentMessageId != null) {
                ConversationKind.Thread
            } else {
                ConversationKind.Channel
            },
        name = name
    )
}

private fun ThreadSnapshot.withReplySummaries(
    threads: List<InboxItem>,
    followedThreadKeys: Set<String> = emptySet(),
    authority: ThreadReplySummariesAuthority = ThreadReplySummariesAuthority.Targeted,
    channelSummariesAuthoritative: Boolean = false,
    channelSummaryParentIds: Set<String> = emptySet(),
    logger: (String) -> Unit
): ThreadSnapshot {
    if (threads.isEmpty()) {
        val updatedSummaries =
            if (
                replySummaries.channelSummariesAuthoritative == channelSummariesAuthoritative &&
                replySummaries.channelSummaryParentIds == channelSummaryParentIds
            ) {
                replySummaries
            } else {
                replySummaries.copy(
                    channelSummariesAuthoritative = channelSummariesAuthoritative,
                    channelSummaryParentIds = channelSummaryParentIds,
                )
            }
        return if (replySummariesAuthority == authority && updatedSummaries == replySummaries) {
            this
        } else {
            copy(replySummaries = updatedSummaries, replySummariesAuthority = authority)
        }
    }
    val summariesByParentMessageId =
        threads
            .asSequence()
            .mapNotNull { thread -> thread.parentMessageId?.let { it.value to thread } }
            .toMap()
    val summariesByThreadChannelId =
        threads
            .asSequence()
            .flatMap { thread ->
                sequenceOf(
                    thread.threadChannelId?.value?.let { it to thread },
                    thread.channelId.value to thread
                ).filterNotNull()
            }
            .toMap()
    var joinMissCount = 0
    var firstJoinMissMessageId: MessageId? = null
    var firstJoinMissThreadChannelId: ChannelId? = null
    val updatedMessages =
        messages.map { message ->
            val summary =
                summariesByParentMessageId[message.id.value]
                    ?: message.threadChannelId?.value?.let(summariesByThreadChannelId::get)
                    ?: threads.firstOrNull { thread -> thread.matchesParentMessage(message.id) }
            if (summary == null) {
                if (message.replyCount == 0) {
                    joinMissCount += 1
                    if (firstJoinMissMessageId == null) {
                        firstJoinMissMessageId = message.id
                        firstJoinMissThreadChannelId = message.threadChannelId
                    }
                }
                return@map message
            }
            val summaryThreadChannelId = summary.threadChannelId ?: summary.channelId
            logger(
                "summary_join parentMessageId=${message.id.value} " +
                    "channelId=${message.channelId?.value.orEmpty()} " +
                    "threadChannelId=${summaryThreadChannelId.value} " +
                    "replyCount=${maxOf(message.replyCount, summary.replyCount)} " +
                    "unreadCount=${summary.unreadCount} " +
                    "firstUnreadMessageId=${summary.firstUnreadMessageId?.value ?: "null"} " +
                    "source=channel_threads"
            )
            message.copy(
                threadChannelId = message.threadChannelId ?: summaryThreadChannelId,
                replyCount = summary.replyCount.coerceAtLeast(0),
                unreadReplyCount = maxOf(message.unreadReplyCount, summary.unreadCount),
                firstUnreadReplyMessageId = message.firstUnreadReplyMessageId ?: summary.firstUnreadMessageId,
                isThreadFollowed =
                    message.isThreadFollowed || summary.isFollowing == true || summary.key in followedThreadKeys
            )
        }
    if (joinMissCount > 0) {
        val candidates =
            threads.take(2).joinToString { thread ->
                "ch=${thread.channelId.value.take(8)} " +
                    "pMsgId=${thread.parentMessageId?.value?.take(8) ?: "null"}"
            }
        logger(
            "summary_join_miss_count count=$joinMissCount " +
                "firstMsgId=${firstJoinMissMessageId?.value?.take(8).orEmpty()} " +
                "firstThreadCh=${firstJoinMissThreadChannelId?.value?.take(8) ?: "null"} " +
                "threadCandidates=[$candidates] source=channel_threads"
        )
    }
    return copy(
        messages = updatedMessages,
        replySummaries =
            ThreadReplySummariesSnapshot(
                threads = threads,
                followedThreadKeys = followedThreadKeys,
                channelSummariesAuthoritative = channelSummariesAuthoritative,
                channelSummaryParentIds = channelSummaryParentIds,
            ),
        replySummariesAuthority = authority,
    )
}

@RaftCoreInternalApi
fun ThreadReplySummariesSnapshot.toAuthoritativeReplySnapshots(
    page: ThreadRepliesPageIdentity,
    zeroReplyParents: Collection<Pair<String, String>> = emptyList(),
): List<ThreadRepliesAuthoritativeSnapshot> {
    if (!page.isValid() || !channelSummariesAuthoritative) return emptyList()
    val byParentId = LinkedHashMap<String, ThreadRepliesAuthoritativeSnapshot>(threads.size + zeroReplyParents.size)
    threads.forEach { summary ->
        val parentMessageId = summary.parentMessageId?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
        if (parentMessageId !in channelSummaryParentIds) return@forEach
        val threadChannelId = (summary.threadChannelId ?: summary.channelId).value.trim().takeIf { it.isNotEmpty() }
            ?: return@forEach
        val identity =
            ThreadRepliesScopeIdentity(
                page = page,
                parentMessageId = parentMessageId,
                threadChannelId = threadChannelId,
            ).takeIf(ThreadRepliesScopeIdentity::isValid)
                ?: return@forEach
        if (parentMessageId !in byParentId) {
            byParentId[parentMessageId] =
                ThreadRepliesAuthoritativeSnapshot(
                    identity = identity,
                    replies = summary.latestReplies,
                    replyCount = summary.replyCount.coerceAtLeast(0),
                )
        }
    }
    zeroReplyParents.forEach { (rawParentId, rawThreadId) ->
        val parentId = rawParentId.trim().takeIf { it.isNotEmpty() } ?: return@forEach
        if (parentId in byParentId) return@forEach
        val threadId = rawThreadId.trim().takeIf { it.isNotEmpty() } ?: return@forEach
        val identity =
            ThreadRepliesScopeIdentity(
                page = page,
                parentMessageId = parentId,
                threadChannelId = threadId,
            ).takeIf(ThreadRepliesScopeIdentity::isValid)
                ?: return@forEach
        byParentId[parentId] =
            ThreadRepliesAuthoritativeSnapshot(
                identity = identity,
                replies = emptyList(),
                replyCount = 0,
            )
    }
    return byParentId.values.toList()
}

@RaftCoreInternalApi
fun ThreadSnapshot.toAuthoritativeReplySnapshots(
    page: ThreadRepliesPageIdentity,
): List<ThreadRepliesAuthoritativeSnapshot> {
    if (
        replySummariesAuthority != ThreadReplySummariesAuthority.Embedded &&
        replySummariesAuthority != ThreadReplySummariesAuthority.Targeted
    ) {
        return emptyList()
    }
    val zeroReplyParents =
        if (replySummariesAuthority == ThreadReplySummariesAuthority.Embedded) {
            messages.mapNotNull { message ->
                val threadId = message.threadChannelId?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                if (message.replyCount > 0) return@mapNotNull null
                message.id.value to threadId
            }
        } else {
            emptyList()
        }
    return replySummaries.toAuthoritativeReplySnapshots(page = page, zeroReplyParents = zeroReplyParents)
}

private fun InboxItem.matchesParentMessage(messageId: MessageId): Boolean {
    val candidateIds =
        listOfNotNull(
            parentMessageId?.value,
            lastMessageId?.value,
            latestActivityMessageId?.value,
            parentMessagePreview?.extractRaftMessageReferenceId(),
            latestActivityPreview?.extractRaftMessageReferenceId(),
            lastMessagePreview?.extractRaftMessageReferenceId(),
            threadChannelId?.value,
            channelId.value,
            key.removePrefix("thread:").takeIf { it != key }
        )
    return candidateIds.any { candidate -> messageId.value.matchesThreadSummaryId(candidate) }
}

private fun String.extractRaftMessageReferenceId(): String? =
    Regex("#[A-Za-z0-9_-]+:([A-Fa-f0-9]{8})(?:[A-Fa-f0-9-]{0,28})?")
        .find(this)
        ?.groupValues
        ?.getOrNull(1)

private fun String.matchesThreadSummaryId(candidate: String): Boolean {
    if (equals(candidate, ignoreCase = true)) return true
    val parentShortId = take(8)
    val candidateShortId = candidate.take(8)
    return parentShortId.length == 8 &&
        candidateShortId.length == 8 &&
        parentShortId.equals(candidateShortId, ignoreCase = true)
}

private fun ConversationSummary.withThreadAnchor(
    parentMessage: Message?,
    streamChannelId: ChannelId,
    parentChannelName: String? = null
): ConversationSummary {
    fun ConversationSummary.withParentNameFallback(): ConversationSummary {
        val fallbackName =
            parentChannelName
                ?.let { candidate -> conversationSafeDisplayTitleOrNull(candidate, headerIdentityIds()) }
                ?.takeIf { nameIsBlankOrIdentity() }
                ?: return this
        return copy(name = fallbackName)
    }
    if (kind == ConversationKind.Thread && thread?.streamChannelId == null) {
        return copy(thread = thread?.copy(streamChannelId = streamChannelId)).withParentNameFallback()
    }
    val parentChannelId = parentMessage?.channelId ?: return withParentNameFallback()
    return copy(
        threadId = threadIdentity(parentChannelId, parentMessage.id),
        channelId = parentChannelId,
        thread =
            ThreadConversation(
                parentChannelId = parentChannelId,
                parentMessageId = parentMessage.id,
                streamChannelId = parentMessage.threadChannelId ?: streamChannelId,
                parentChannelKind = channelType.normalizedThreadChannelKind()
            ),
        kind = ConversationKind.Thread
    ).withParentNameFallback()
}

private fun ThreadSnapshot.withReplyThreadConversation(
    parentChannelId: ChannelId,
    parentMessageId: MessageId,
    streamChannelId: ChannelId
): ThreadSnapshot =
    copy(
        conversation =
            conversation.copy(
                channelId = parentChannelId,
                kind = ConversationKind.Thread,
                thread =
                    ThreadConversation(
                        parentChannelId = parentChannelId,
                        parentMessageId = parentMessageId,
                        streamChannelId = streamChannelId,
                        parentChannelKind = conversation.thread?.parentChannelKind
                    )
            )
    )

@Serializable
data class ThreadChannelActionRequestBody(
    val threadChannelId: String,
)

@Serializable
data class ParentMessageThreadRequestBody(val parentMessageId: String)

private fun ChannelId.toThreadActionBody(): String =
    conversationRepositoryJson.encodeToString(
        ThreadChannelActionRequestBody(threadChannelId = value)
    )

/**
 * `POST /channels/threads/done` body (botiverse/slock 1bb70cbeb,
 * routes/channels.ts:2014): same omitted-vs-storage matrix as inbox Done.
 */
@Serializable
private data class ThreadDoneRequestBody(
    val threadChannelId: String,
    val throughActivitySeq: String? = null,
    val frontierSpace: String? = null,
)

private fun ChannelId.toThreadDoneBody(frontier: InboxDoneFrontier): String =
    inboxDoneRequestJson.encodeToString(
        ThreadDoneRequestBody.serializer(),
        when (frontier) {
            InboxDoneFrontier.Legacy -> ThreadDoneRequestBody(threadChannelId = value)
            is InboxDoneFrontier.Storage ->
                ThreadDoneRequestBody(
                    threadChannelId = value,
                    throughActivitySeq = frontier.throughActivitySeq,
                    frontierSpace = InboxDoneFrontierSpaceStorage,
                )
        }
    )

private fun MessageId.toParentMessageThreadBody(): String =
    conversationRepositoryJson.encodeToString(ParentMessageThreadRequestBody(parentMessageId = value))

private fun PlatformFile.toMultipartFile(): MultipartFile =
    MultipartFile(
        name = "files",
        fileName = fileName,
        mimeType = mimeType ?: "application/octet-stream",
        bytes = bytes,
        fileRef = fileRef,
        sizeBytes = sizeBytes
    )

private fun attachmentUploadCapabilitiesBodyTelemetry(body: String): String =
    runCatching {
        val capabilities = parseSharedAttachmentUploadCapabilities(body)
        " maxBytes=${capabilities.maxBytes} " +
            "directUploadThresholdBytes=${capabilities.directUploadThresholdBytes ?: "null"} " +
            "directUploadEnabled=${capabilities.directUploadEnabled}"
    }.getOrElse {
        " attachmentUploadCapabilitiesParseError=true"
    }

private suspend fun <T> executeConversationWithDiagnostics(
    emptyReason: EmptyReason,
    block: suspend () -> HomeNetworkResponse,
    emptyWhen: (T) -> Boolean = { false },
    source: String? = null,
    diagnosticsLogger: (String) -> Unit = {},
    bodyEventFields: ((String) -> String)? = null,
    /** Task #164: tags a body the server served from its remembered copy (`X-Raft-Stale`); always Content. */
    markStale: ((T, RaftStaleReason, Long?, Long?) -> T)? = null,
    parseDispatcher: CoroutineDispatcher,
    mapper: (String) -> T
): DataResult<T> {
    var statusCode: Int? = null
    return try {
        val response = block()
        statusCode = response.code
        if (!response.isSuccessful) return response.toConversationDataError()
        val body = response.bodyText.orEmpty()
        if (body.isBlank()) return DataResult.Empty(emptyReason)
        val sourceLabel = source ?: "conversation"
        val responseBytes = body.encodeToByteArray().size
        val parseDispatcherLabel =
            if (parseDispatcher === RaftJsonParseDispatcher) RAFT_JSON_PARSE_DISPATCHER_LABEL else parseDispatcher.toString()
        diagnosticsLogger(
            "conversation_network_body_received source=$sourceLabel code=${response.code} " +
                "responseBytes=$responseBytes hasBody=${response.bodyText != null}" +
                (bodyEventFields?.invoke(body) ?: "")
        )
        val parseStartedAt = TimeSource.Monotonic.markNow()
        diagnosticsLogger(
            "conversation_parse_start source=$sourceLabel responseBytes=$responseBytes " +
                "dispatcher=$parseDispatcherLabel"
        )
        val result =
            withContext(parseDispatcher) {
                mapper(body)
            }
        val staleReason = markStale?.let { response.raftStaleReason() }
        val dataResult =
            when {
                staleReason != null ->
                    DataResult.Content(
                        markStale(result, staleReason, response.raftRetryAfterMillis(), response.raftStaleAgeMillis())
                    )
                emptyWhen(result) -> DataResult.Empty(emptyReason)
                else -> DataResult.Content(result)
            }
        diagnosticsLogger(
            "conversation_parse_result source=$sourceLabel result=${dataResult.conversationDiagnosticsResult()} " +
                "durationMs=${parseStartedAt.elapsedNow().inWholeMilliseconds} " +
                "dispatcher=$parseDispatcherLabel"
        )
        dataResult
    } catch (cancellation: kotlinx.coroutines.CancellationException) {
        throw cancellation
    } catch (exception: Exception) {
        if (source != null) {
            diagnosticsLogger(
                "parse_failed source=$source stage=response_or_mapper status=${statusCode ?: "unknown"} exception=${exception::class.simpleName}"
            )
        }
        val recoverySessionIds =
            (exception as? AttachmentUploadSessionCreateParseException)
                ?.recoveryUploadId
                ?.let(::setOf)
                .orEmpty()
        DataResult.Error(
            ScreenError(
                code = "network_parse_failed",
                retryable = true,
                recoverySessionIds = recoverySessionIds,
                traceId = null,
            )
        )
    }
}

private fun classifyAttachmentUploadPartPutResponse(
    response: HomeNetworkResponse,
): AttachmentUploadPartPutOutcome {
    val code = response.code
    return when {
        code in 200..299 ->
            AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Uploaded, code)
        code == 403 ->
            AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Refused, code)
        code == 404 ->
            AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.UploadGone, code)
        code == 409 &&
            (response.errorBodyText.orEmpty().contains("auth_authority_changed", ignoreCase = true) ||
                response.errorBodyText.orEmpty().contains("route_environment_changed", ignoreCase = true)) ->
            AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.AuthorityChanged, code)
        code == 408 || code == 429 || code in 500..599 ->
            AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Transient, code)
        code == 0 -> {
            val isTimeout =
                response.errorBodyText.orEmpty().contains("timeout", ignoreCase = true) ||
                    response.transportDiagnostics.orEmpty().contains("kind=TIMEOUT", ignoreCase = true)
            AttachmentUploadPartPutOutcome(
                kind = if (isTimeout) AttachmentUploadPartPutOutcomeKind.Stalled else AttachmentUploadPartPutOutcomeKind.Transient,
                httpStatus = null,
            )
        }
        else ->
            AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Rejected, code)
    }
}

private fun <T> HomeNetworkResponse.toConversationDataError(): DataResult<T> {
    val serverMessage = conversationRouteErrorTextOrNull()
    val serverCode = conversationRouteStructuredErrorCodeOrNull()
    val errorPayload = bodyText?.takeIf { it.isNotBlank() } ?: errorBodyText
    val retryAfterMillis = parseSharedAttachmentUploadRetryAfterMillis(errorPayload)
    val missingPartNumbers = parseSharedAttachmentUploadMissingPartNumbers(errorPayload)
    val responseTraceId = traceId
    return when (code) {
        0 ->
            DataResult.Error(
                ScreenError(
                    code = errorBodyText.toConversationTransportErrorCode(),
                    retryable = true,
                    serverCode = serverCode,
                    traceId = null,
                )
            )
        401 -> authRequired(serverMessage)
        403 ->
            if (serverCode != null && isNonPermissionPlanOrQuota403Code(serverCode)) {
                DataResult.Error(
                    ScreenError(
                        code = serverCode,
                        retryable = false,
                        serverMessage = serverMessage,
                        serverCode = serverCode,
                        monthlyUploadQuota =
                            if (
                                serverCode.equals("file_upload_quota_exceeded", ignoreCase = true) ||
                                    serverCode.equals("upload_quota_exceeded", ignoreCase = true)
                            ) {
                                conversationRouteMonthlyUploadQuotaOrNull()
                            } else {
                                null
                            },
                        traceId = responseTraceId,
                    )
                )
            } else {
                DataResult.NoPermission(
                    PermissionBlocker(
                        code = "server_forbidden",
                        requiredCapability = "server_access",
                        serverMessage = serverMessage,
                        serverCode = serverCode,
                        traceId = responseTraceId,
                    )
                )
            }
        in 500..599 ->
            DataResult.Error(
                ScreenError(
                    code = "server_unavailable",
                    retryable = true,
                    serverMessage = serverMessage,
                    serverCode = serverCode,
                    retryAfterSeconds = raftRetryAfterSecondsIfRwOverloaded(),
                    retryAfterMillis = retryAfterMillis,
                    traceId = responseTraceId,
                )
            )
        413 ->
            DataResult.Error(
                ScreenError(
                    code = serverCode ?: "attachment_too_large",
                    retryable = false,
                    serverMessage = serverMessage,
                    serverCode = serverCode,
                    traceId = responseTraceId,
                )
            )
        429 ->
            DataResult.Error(
                ScreenError(
                    code = "http_429",
                    retryable = true,
                    serverMessage = serverMessage,
                    serverCode = serverCode ?: RateLimitedErrorCode,
                    retryAfterSeconds = raftRetryAfterSecondsIfOverloadedOrRateLimited(),
                    retryAfterMillis = retryAfterMillis,
                    traceId = responseTraceId,
                )
            )
        else ->
            DataResult.Error(
                ScreenError(
                    code = "http_$code",
                    retryable = code != 404,
                    serverMessage = serverMessage,
                    serverCode = serverCode,
                    retryAfterMillis = retryAfterMillis,
                    missingPartNumbers = missingPartNumbers,
                    historyLimitedTarget =
                        if (code == 404 && serverCode == MessageContextHistoryLimitedCode) {
                            parseMessageContextHiddenTarget(errorPayload)
                        } else {
                            null
                        },
                    traceId = responseTraceId,
                )
            )
    }
}

@Serializable
private data class ConversationRouteErrorDto(
    val error: String? = null,
    val message: String? = null,
)

@Serializable
private data class ConversationRouteStructuredErrorDto(
    val code: String? = null,
    val errorCode: String? = null,
)

@Serializable
private data class ConversationRouteUploadQuotaErrorDto(
    val monthlyUpload: ConversationRouteMonthlyUploadQuotaDto? = null,
    val quota: ConversationRouteMonthlyUploadQuotaDto? = null,
)

@Serializable
private data class ConversationRouteMonthlyUploadQuotaAppSumoDto(
    val tier: Int? = null,
)

@Serializable
private data class ConversationRouteMonthlyUploadQuotaDto(
    val month: String? = null,
    val limited: Boolean? = null,
    val limitBytes: Long? = null,
    val remainingBytes: Long? = null,
    val usedBytes: Long? = null,
    val reservedBytes: Long? = null,
    val source: String? = null,
    val appsumo: ConversationRouteMonthlyUploadQuotaAppSumoDto? = null,
)

private fun HomeNetworkResponse.conversationRouteMonthlyUploadQuotaOrNull(): SettingsBillingFileUploadQuotaSnapshot? {
    val payload =
        bodyText?.takeIf { it.isNotBlank() }
            ?: errorBodyText?.takeIf { it.isNotBlank() }
            ?: return null
    val dto =
        runCatching {
            conversationRepositoryJson.decodeFromString<ConversationRouteUploadQuotaErrorDto>(payload)
        }.getOrNull() ?: return null
    val raw = dto.monthlyUpload ?: dto.quota ?: return null
    val limitBytes = raw.limitBytes ?: return null
    val remainingBytes = raw.remainingBytes ?: return null
    if (raw.limited == false || limitBytes <= 0L || remainingBytes < 0L) return null
    val rawSource = raw.source?.trim()?.takeIf { it.isNotEmpty() }
    val appSumoTier = raw.appsumo?.tier
    val source =
        if (rawSource.equals("appsumo", ignoreCase = true) || (appSumoTier != null && appSumoTier in 1..4)) {
            "appsumo"
        } else {
            rawSource
        }
    val month = raw.month?.trim()?.takeIf { it.isNotEmpty() }
    if (month == null && source != "appsumo") return null
    return SettingsBillingFileUploadQuotaSnapshot(
        month = month,
        limited = true,
        limitBytes = limitBytes,
        remainingBytes = remainingBytes,
        usedBytes = raw.usedBytes?.takeIf { it >= 0L },
        reservedBytes = raw.reservedBytes?.takeIf { it >= 0L },
        source = source,
    )
}

private fun HomeNetworkResponse.conversationRouteStructuredErrorCodeOrNull(): String? {
    val payload =
        bodyText?.takeIf { it.isNotBlank() }
            ?: errorBodyText?.takeIf { it.isNotBlank() }
            ?: return null
    val dto =
        runCatching {
            conversationRepositoryJson.decodeFromString<ConversationRouteStructuredErrorDto>(payload)
        }.getOrNull()
    return dto?.code?.trim()?.takeIf { it.isNotBlank() }
        ?: dto?.errorCode?.trim()?.takeIf { it.isNotBlank() }
}

/**
 * Validate a single path segment for `DELETE /api/attachments/:id/draft`: non-blank, no path
 * separators, query/fragment delimiters, whitespace, control chars, or dot segments.
 */
@RaftCoreInternalApi fun isSafeDraftAttachmentIdSegment(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") return false
    return trimmed.none { ch ->
        ch == '/' || ch == '\\' || ch == '?' || ch == '#' || ch.isWhitespace() || ch.isISOControl()
    }
}

/**
 * Server contract for `DELETE /api/attachments/:id/draft` (botiverse/slock #17244):
 * - `204` (any 2xx): draft reservation canceled and bytes released immediately.
 * - `404` with `code == "attachment_not_found"`: reservation is already gone.
 * - `409` with `code == "attachment_already_consumed"`: attachment was already linked to a sent message.
 * Every other error (including bare 404/409 without matching structured code, 5xx, network/timeout)
 * stays an error so the composer retains the ID and offers retry.
 */
@RaftCoreInternalApi fun isDraftAttachmentDiscardSuccess(response: HomeNetworkResponse): Boolean {
    if (response.isSuccessful) return true
    val serverCode = response.conversationRouteStructuredErrorCodeOrNull()
    return (response.code == 404 && serverCode == "attachment_not_found") ||
        (response.code == 409 && serverCode == "attachment_already_consumed")
}

private fun HomeNetworkResponse.conversationRouteErrorTextOrNull(): String? {
    val payload = bodyText?.takeIf { it.isNotBlank() }
        ?: errorBodyText?.takeIf { it.isNotBlank() }
        ?: return null
    return runCatching {
        val dto = conversationRepositoryJson.decodeFromString(ConversationRouteErrorDto.serializer(), payload)
        dto.error?.trim()?.takeIf { it.isNotBlank() }
            ?: dto.message?.trim()?.takeIf { it.isNotBlank() }
    }.getOrNull()
}

private fun String?.toConversationTransportErrorCode(): String {
    val text = orEmpty().lowercase()
    return when {
        "unable to resolve host" in text ||
            "unknown host" in text ||
            "could not resolve host" in text ||
            "no address associated with hostname" in text ||
            "nodename nor servname" in text -> "network_dns_failed"
        "timeout" in text || "timed out" in text -> "network_timeout"
        "failed to connect" in text ||
            "connection refused" in text ||
            "connection reset" in text -> "network_connect_failed"
        else -> "network_unavailable"
    }
}

private fun authRequired(): DataResult.NoPermission =
    authSessionRequiredResult()

private fun authRequired(serverMessage: String?): DataResult.NoPermission =
    authSessionRequiredResult(serverMessage)

private fun directSessionAuthorityRequired(): DataResult.Error =
    DataResult.Error(
        ScreenError(
            code = "attachment_upload_authority_binding_required",
            retryable = false,
            traceId = null,
        )
    )
