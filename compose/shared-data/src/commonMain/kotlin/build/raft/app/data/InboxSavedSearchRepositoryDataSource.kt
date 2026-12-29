package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val inboxSavedSearchRepositoryJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** Done bodies omit absent frontier fields instead of encoding JSON null. */
@RaftCoreInternalApi val inboxDoneRequestJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/** The only `frontierSpace` the server accepts (routes/channels.ts:1497, 2014). */
@RaftCoreInternalApi const val InboxDoneFrontierSpaceStorage = "storage"

private suspend fun RaftNetworkClient.inbox(
    priority: DataRequestPriority,
    filter: InboxFilter,
    limit: Int,
    offset: Int,
    serverId: ServerId,
    readAllPosition: String? = null,
): HomeNetworkResponse {
    // First-page reads (offset == 0) carry the caller's reason; every offset > 0 page
    // (LoadMore and loadCanonicalDepth continuation pages) sends `page` (slock #16583 / #triage:#618, web parity).
    val baseHeaders =
        if (offset == 0) {
            currentInboxFetchReasonHeaders() + RaftStaleMaxAgeRequestHeaders
        } else {
            mapOf(RaftFetchReasonHeader to InboxFetchReason.Page.wireValue)
        }
    val headers =
        if (readAllPosition != null) {
            baseHeaders + (RaftReadAllPositionHeader to readAllPosition)
        } else {
            baseHeaders
        }
    return requestWithHeaders(
        priority,
        "channels/inbox",
        headers = headers,
        query = inboxRequestQuery(filter, limit, offset),
        serverIdOverride = serverId
    )
}

/**
 * `GET /channels/inbox?ids=` (botiverse/slock routes/channels.ts `parseInboxRowIdsParam`): only these
 * rows, with no other query (the route rejects `ids` combined with a filter, scope or offset). Web
 * `flushRowRereads`: `X-Raft-Fetch-Reason: position_reread` with its trigger and count.
 */
private suspend fun RaftNetworkClient.inboxRows(
    priority: DataRequestPriority,
    rowIds: List<String>,
    serverId: ServerId,
    readAllPosition: String? = null,
): HomeNetworkResponse {
    val baseHeaders = currentInboxFetchReasonHeaders()
    val headers =
        if (readAllPosition != null) {
            baseHeaders + (RaftReadAllPositionHeader to readAllPosition)
        } else {
            baseHeaders
        }
    return requestWithHeaders(
        priority,
        "channels/inbox",
        headers = headers,
        query = inboxRowsRequestQuery(rowIds),
        serverIdOverride = serverId
    )
}

/** `X-Raft-Inbox-Backend` (shared `INBOX_BACKEND_HEADER`): which read source answered, unchanged; null when absent. */
@RaftCoreInternalApi const val RaftInboxBackendHeader = "X-Raft-Inbox-Backend"

@RaftCoreInternalApi fun HomeNetworkResponse.raftInboxBackend(): String? =
    responseHeaders.entries
        .firstOrNull { (name, _) -> name.equals(RaftInboxBackendHeader, ignoreCase = true) }
        ?.value
        ?.firstOrNull()
        ?.takeIf { it.isNotEmpty() }

@RaftCoreInternalApi fun inboxRowsRequestQuery(rowIds: List<String>): List<Pair<String, String>> =
    listOf("ids" to rowIds.distinct().take(ActivityRowRereadIdsMax).joinToString(","))

/**
 * `GET /channels/inbox` query (botiverse/slock routes/channels.ts `channelRouter.get("/inbox")`):
 * `filter`, `limit`, `offset`, and `scope` for a scoped filter (Pinned: `scope=pinned`, Saved: `scope=saved`,
 * Tasks: `scope=tasks`, Artifacts: `scope=artifacts`).
 */
@RaftCoreInternalApi fun inboxRequestQuery(filter: InboxFilter, limit: Int, offset: Int): List<Pair<String, String>> =
    listOfNotNull(
        "filter" to filter.wireValue,
        "limit" to limit.toString(),
        "offset" to offset.toString(),
        filter.scopeWireValue?.let { "scope" to it },
    )

/**
 * `GET /channels/inbox` with web's single RisingWave-overload retry
 * (botiverse/slock 1bb70cbeb, packages/web/src/api/overloadRetry.ts): a
 * `503 {code:"rw_overloaded", retryable:true}` is retried once after
 * `Retry-After` (default 2s, capped at 10s). One retry only: more would add
 * load while RisingWave is behind.
 */
private suspend fun RaftNetworkClient.inboxWithRwOverloadRetry(
    priority: DataRequestPriority,
    filter: InboxFilter,
    limit: Int,
    offset: Int,
    serverId: ServerId,
    readAllPosition: String? = null,
): HomeNetworkResponse {
    val first = inbox(priority, filter, limit, offset, serverId, readAllPosition)
    val retryDelayMillis = first.rwOverloadRetryDelayMillis() ?: return first
    delay(retryDelayMillis)
    return inbox(priority, filter, limit, offset, serverId, readAllPosition)
}

private const val RwOverloadDefaultRetryAfterMillis = 2_000L
private const val RwOverloadMaxRetryAfterMillis = 10_000L

@RaftCoreInternalApi fun HomeNetworkResponse.rwOverloadRetryDelayMillis(): Long? {
    if (!isRetryableRwOverload()) return null
    val seconds =
        responseHeaders.entries
            .firstOrNull { (name, _) -> name.equals("retry-after", ignoreCase = true) }
            ?.value
            ?.firstOrNull()
            ?.trim()
            ?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 0.0 }
            ?: return RwOverloadDefaultRetryAfterMillis
    return minOf((seconds * 1_000.0).toLong(), RwOverloadMaxRetryAfterMillis)
}

private suspend fun RaftNetworkClient.markInboxDone(
    priority: DataRequestPriority,
    bodyText: String,
    serverId: ServerId? = null,
): HomeNetworkResponse =
    retryingReadMutationBusy {
        requestIdempotent(priority = priority, path = "channels/inbox/done", method = "POST", serverIdOverride = serverId, bodyText = bodyText)
    }

private suspend fun RaftNetworkClient.saved(
    priority: DataRequestPriority,
    limit: Int,
    offset: Int,
    serverId: ServerId
): HomeNetworkResponse =
    request(
        priority,
        "channels/saved",
        query = listOf("limit" to limit.toString(), "offset" to offset.toString()),
        serverIdOverride = serverId
    )

/**
 * `GET /channels/saved?ids=<csv>` (`#raft-architecture:#84`): batch-hydrate specific saved
 * message IDs (deduped, capped at [SAVED_MESSAGE_IDS_MAX], no other query params).
 */
@RaftCoreInternalApi fun savedByIdsRequestQuery(messageIds: List<String>): List<Pair<String, String>> =
    listOf(
        "ids" to messageIds
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(SAVED_MESSAGE_IDS_MAX)
            .joinToString(",")
    )

private suspend fun RaftNetworkClient.savedByIds(
    priority: DataRequestPriority,
    messageIds: List<String>,
    serverId: ServerId,
): HomeNetworkResponse =
    request(
        priority,
        "channels/saved",
        query = savedByIdsRequestQuery(messageIds),
        serverIdOverride = serverId,
    )

private suspend fun RaftNetworkClient.saveMessage(
    priority: DataRequestPriority,
    bodyText: String,
    serverId: ServerId
): HomeNetworkResponse =
    requestIdempotent(priority = priority, path = "channels/saved", method = "POST", bodyText = bodyText, serverIdOverride = serverId)

private suspend fun RaftNetworkClient.unsaveMessage(
    priority: DataRequestPriority,
    messageId: MessageId,
    serverId: ServerId
): HomeNetworkResponse =
    requestIdempotent(priority = priority, path = "channels/saved/${messageId.value}", method = "DELETE", serverIdOverride = serverId)

/** Server cap on `POST /api/channels/saved/check` (`slock` `routes/channels.ts`: `message_ids_too_many`). */
const val SAVED_MESSAGE_CHECK_MAX_BATCH_SIZE: Int = 200

private suspend fun RaftNetworkClient.checkSavedMessages(
    priority: DataRequestPriority,
    bodyText: String,
    serverId: ServerId
): HomeNetworkResponse =
    requestIdempotent(priority = priority, path = "channels/saved/check", method = "POST", bodyText = bodyText, serverIdOverride = serverId)

private suspend fun RaftNetworkClient.searchMessages(
    priority: DataRequestPriority,
    query: String,
    limit: Int,
    offset: Int,
    cursor: String?,
    options: SearchQueryOptions,
    serverId: ServerId
): HomeNetworkResponse =
    requestWithHeaders(
        priority,
        "messages/search",
        headers = MESSAGE_SEARCH_REQUEST_HEADERS,
        query = searchRequestQuery(query, limit, offset, cursor, options),
        serverIdOverride = serverId
    )

/**
 * slock `X-Raft-Client-Capabilities` token: this build shows an incomplete relevance answer
 * (`incomplete` / `searchedThrough`, with or without `relevanceFallback`) as "No matches yet" and
 * continues it from `nextCursor` (#proj-mobile:#721). A server that predates it ignores it.
 */
@RaftCoreInternalApi const val SEARCH_INCOMPLETE_RELEVANCE_CLIENT_CAPABILITY = "search-incomplete-relevance@1"

/** Extra headers on every `GET /messages/search` (comma-separated capability tokens). */
@RaftCoreInternalApi val MESSAGE_SEARCH_REQUEST_HEADERS: Map<String, String> =
    mapOf(RAFT_CLIENT_CAPABILITIES_HEADER to listOf(SEARCH_INCOMPLETE_RELEVANCE_CLIENT_CAPABILITY).joinToString(", "))

/**
 * `GET /messages/search` query (botiverse/slock routes/messages.ts `messageRouter.get("/search")`),
 * built like the web's `buildMessageSearchParams` + `loadMoreResults`:
 * - one `senderId` at most: the route reads it only as a single string, so a repeated one would
 *   drop the sender filter;
 * - a walk `cursor` replaces `offset` when [searchWalkCursorApplies] (a text query: a recent page,
 *   or a relevance page answered newest first); otherwise the page starts at `offset`. Sort,
 *   channelId and every other filter go with the cursor unchanged.
 */
@RaftCoreInternalApi fun searchRequestQuery(
    query: String,
    limit: Int,
    offset: Int,
    cursor: String?,
    options: SearchQueryOptions
): List<Pair<String, String>> {
    val searchQuery = toMessageSearchQuery(query)
    val walkCursor = cursor?.takeIf { it.isNotEmpty() && searchWalkCursorApplies(searchQuery) }
    return listOfNotNull(
        "q" to searchQuery,
        "limit" to limit.toString(),
        if (walkCursor != null) "cursor" to walkCursor else "offset" to offset.toString(),
        options.sort.wireValue?.let { "sort" to it },
        options.senderId?.trim()?.takeIf { it.isNotBlank() }?.let { "senderId" to it },
        options.scopes
            .takeIf { SearchScope.Mentioned in it }
            ?.let { "mentionTarget" to "self" },
        options.scopes.exclusiveSenderTypeWireValue()?.let { "senderType" to it },
        options.channelId?.value?.let { "channelId" to it },
        options.afterIso?.takeIf { it.isNotBlank() }?.let { "after" to it },
        options.beforeIso?.takeIf { it.isNotBlank() }?.let { "before" to it }
    )
}

class RealInboxRepository(
    private val sessionStore: RaftAuthSessionStore,
    private val networkClient: RaftNetworkClient,
    private val logger: (String) -> Unit = {},
    private val warningLogger: (String) -> Unit = {},
    /**
     * Where inbox response bodies are decoded. Production keeps them off the store/caller thread on
     * [RaftJsonParseDispatcher]; virtual-time tests may pass an inline test dispatcher.
     */
    private val parseDispatcher: CoroutineDispatcher = RaftJsonParseDispatcher,
    private val readAllPositionRegistry: ActivityReadAllPositionRegistry = ProcessActivityReadAllPositionRegistry,
) : InboxRepository {
    override suspend fun loadInitial(
        serverId: ServerId,
        filter: InboxFilter,
        limit: Int
    ): DataResult<InboxSnapshot> = load(serverId, filter, limit, offset = 0)

    override suspend fun loadMore(
        serverId: ServerId,
        filter: InboxFilter,
        offset: Int,
        limit: Int
    ): DataResult<InboxSnapshot> = load(serverId, filter, limit, offset)

    override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier): DataResult<InboxDoneResult> =
        markDone(serverId = null, channelId = channelId, frontier = frontier)

    override suspend fun markDone(
        serverId: ServerId?,
        channelId: ChannelId,
        frontier: InboxDoneFrontier,
    ): DataResult<InboxDoneResult> {
        // A named server must be one of the signed-in account's (as [loadRows]); null: the selected one.
        val targetServerId =
            if (serverId != null) {
                (sessionStore.serverContext(serverId) ?: return authRequired()).server.id
            } else {
                sessionStore.readSession() ?: return authRequired()
                null
            }
        return executeInboxLike(
            emptyReason = EmptyReason.NoInboxItems,
            block = {
                networkClient.markInboxDone(
                    DataRequestPriority.Foreground,
                    buildSharedInboxDoneBody(channelId, frontier),
                    targetServerId,
                )
            },
            errorTextDecoder = HomeNetworkResponse::inboxRouteErrorTextOrNull,
            source = "inbox_mark_done",
            parseDispatcher = parseDispatcher,
            warningLogger = warningLogger,
            mapper = { InboxDoneResult(channelId) }
        )
    }

    override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
        val context = sessionStore.serverContext(serverId) ?: return authRequired()
        val readAllToken = readAllPositionRegistry.currentToken(context.accountId, serverId.value)
        return executeInboxLike(
            emptyReason = EmptyReason.NoInboxItems,
            block = { networkClient.inboxRows(DataRequestPriority.Visible, rowIds, serverId, readAllPosition = readAllToken) },
            errorTextDecoder = HomeNetworkResponse::inboxRouteErrorTextOrNull,
            source = "inbox_rows",
            parseDispatcher = parseDispatcher,
            annotate = { snapshot, response ->
                snapshot.copy(
                    inboxBackend = response.raftInboxBackend(),
                    readAllIncluded = response.raftReadAllIncluded(),
                    readAllPositionSent = readAllToken,
                )
            },
            diagnosticsLogger = logger,
            warningLogger = warningLogger,
            mapper = { bodyText ->
                val parsed = parseSharedInboxSnapshot(bodyText)
                    ?: throw IllegalStateException("Inbox rows response missing items")
                // `{ items }` only: the rows asked for that still qualify. No totals, no paging.
                InboxSnapshot(server = context.server, items = parsed.items, hasMore = false)
            }
        )
    }

    private suspend fun load(
        serverId: ServerId,
        filter: InboxFilter,
        limit: Int,
        offset: Int
    ): DataResult<InboxSnapshot> {
        val context = sessionStore.serverContext(serverId) ?: return authRequired()
        val readAllToken = readAllPositionRegistry.currentToken(context.accountId, serverId.value)
        return executeInboxLike(
            emptyReason = EmptyReason.NoInboxItems,
            block = {
                networkClient.inboxWithRwOverloadRetry(
                    DataRequestPriority.Visible,
                    filter,
                    limit,
                    offset,
                    serverId,
                    readAllPosition = readAllToken,
                )
            },
            // A defensive attention-filter projection may remove every row in
            // a malformed/lagging page while later pages still exist. Keep
            // that page Content so the Activity store can advance the raw
            // offset instead of terminating pagination early. Likewise, keep
            // empty pages carrying `X-Raft-Read-All-Included` (e.g. an Unread
            // catch-up response after Mark all as read) as Content so the store
            // observes the verdict and settles `serverPending`.
            emptyWhen = { it.items.isEmpty() && !it.hasMore && it.readAllIncluded == null },
            errorTextDecoder = HomeNetworkResponse::inboxRouteErrorTextOrNull,
            source = "inbox",
            parseDispatcher = parseDispatcher,
            diagnosticsLogger = logger,
            warningLogger = warningLogger,
            markStale = { snapshot, reason, retryAfter, ageMillis ->
                snapshot.copy(
                    staleReason = reason,
                    staleRetryAfterMillis = retryAfter,
                    staleAgeMillis = ageMillis,
                )
            },
            annotate = { snapshot, response ->
                snapshot.copy(
                    inboxBackend = response.raftInboxBackend(),
                    readAllIncluded = response.raftReadAllIncluded(),
                    readAllPositionSent = readAllToken,
                )
            },
            mapper = { bodyText ->
                val parsed = parseSharedInboxSnapshot(bodyText)
                    ?: throw IllegalStateException("Inbox response missing items")
                val conversationItems = parsed.items.filterNot { it.kind == build.raft.app.model.InboxItemKind.Object }
                if ((parsed.totalCount != conversationItems.size) ||
                    (parsed.totalUnreadCount != conversationItems.sumOf { it.unreadCount })
                ) {
                    logger(
                        "inbox_count_override serverId=${serverId.value} filter=${filter.wireValue} offset=$offset wireTotal=${parsed.totalCount} wireUnread=${parsed.totalUnreadCount} itemCount=${parsed.items.size} itemUnread=${parsed.items.sumOf { it.unreadCount }}"
                    )
                }
                InboxSnapshot(
                    server = context.server,
                    items = parsed.items,
                    totalCount = parsed.totalCount,
                    totalUnreadCount = parsed.totalUnreadCount,
                    hasMore = parsed.hasMore,
                    activeUnreadCount = parsed.activeUnreadCount,
                    objectCounts = parsed.objectCounts,
                    // Keep page advancement based on raw server rows. The
                    // client may project every row out of an attention filter
                    // when a lagging/older server includes an unfollowed
                    // thread; advancing by projected size would repeat the
                    // same page forever.
                    nextOffset = offset + parsed.rawItemCount
                ).projectActivityFilter(filter)
                    .copy(nextOffset = offset + parsed.rawItemCount)
            }
        )
    }
}

@RaftCoreInternalApi class ProcessActivityUnreadRepository(
    private val sessionStore: RaftAuthSessionStore,
    private val networkClient: RaftNetworkClient,
    private val logger: (String) -> Unit = {},
    private val warningLogger: (String) -> Unit = {},
    private val parseDispatcher: CoroutineDispatcher = RaftJsonParseDispatcher,
    private val readAllPositionRegistry: ActivityReadAllPositionRegistry = ProcessActivityReadAllPositionRegistry,
) {
    suspend fun load(
        owner: ProcessActivityUnreadOwner,
        priority: DataRequestPriority
    ): DataResult<ActivityUnreadSummarySnapshot> {
        val serverId = ServerId(owner.serverId)
        val session = sessionStore.readSession() ?: return authRequired()
        if (session.user.id.trim() != owner.accountId.trim()) return authRequired()
        if (session.servers.none { server -> server.id == owner.serverId }) return authRequired()
        val readAllToken = readAllPositionRegistry.currentToken(owner.accountId, owner.serverId)
        return executeInboxLike(
            emptyReason = EmptyReason.NoInboxItems,
            block = {
                networkClient.inboxWithRwOverloadRetry(
                    priority = priority,
                    filter = InboxFilter.All,
                    limit = 1,
                    offset = 0,
                    serverId = serverId,
                    readAllPosition = readAllToken,
                )
            },
            errorTextDecoder = HomeNetworkResponse::inboxRouteErrorTextOrNull,
            source = "process_activity_unread",
            parseDispatcher = parseDispatcher,
            diagnosticsLogger = logger,
            warningLogger = warningLogger,
            markStale = { snapshot, reason, _, _ -> snapshot.copy(staleReason = reason) },
            annotate = { snapshot, response ->
                snapshot.copy(
                    readAllIncluded = response.raftReadAllIncluded(),
                    readAllPositionSent = readAllToken,
                )
            },
            mapper = { bodyText ->
                val parsed = parseSharedInboxSnapshot(bodyText)
                    ?: throw IllegalStateException("Activity unread response missing summary")
                // The badge adds the object rows' unread itself (activityObjectsContract.ts): the
                // conversation counts never include them.
                val objectUnread = parsed.objectCounts?.objectUnreadCount ?: 0
                val objectTotal = parsed.objectCounts?.objectCount ?: 0
                ActivityUnreadSummarySnapshot(
                    totalUnreadCount = parsed.totalUnreadCount + objectUnread,
                    totalCount = parsed.totalCount + objectTotal,
                    objectUnreadCount = objectUnread,
                    objectCount = objectTotal,
                )
            }
        )
    }
}

class RealSavedRepository(
    private val sessionStore: RaftAuthSessionStore,
    private val networkClient: RaftNetworkClient,
    private val warningLogger: (String) -> Unit = {}
) : SavedRepository, SavedStatusRepository {
    override suspend fun loadInitial(serverId: ServerId, limit: Int): DataResult<SavedSnapshot> =
        load(serverId, limit, offset = 0, priority = DataRequestPriority.Visible)

    override suspend fun loadInitial(
        serverId: ServerId,
        limit: Int,
        priority: DataRequestPriority
    ): DataResult<SavedSnapshot> = load(serverId, limit, offset = 0, priority = priority)

    override suspend fun loadMore(
        serverId: ServerId,
        offset: Int,
        limit: Int
    ): DataResult<SavedSnapshot> = load(serverId, limit, offset, priority = DataRequestPriority.Visible)

    override suspend fun loadByIds(
        serverId: ServerId,
        messageIds: List<String>,
        priority: DataRequestPriority,
    ): DataResult<List<InboxItem>> {
        sessionStore.serverContext(serverId) ?: return authRequired()
        val normalizedIds =
            messageIds
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(SAVED_MESSAGE_IDS_MAX)
        if (normalizedIds.isEmpty()) return DataResult.Content(emptyList())
        var lastResponseCode: Int? = null
        val rawResult =
            executeInboxLike(
                emptyReason = EmptyReason.NoInboxItems,
                block = {
                    networkClient.savedByIds(priority, normalizedIds, serverId).also {
                        lastResponseCode = it.code
                    }
                },
                errorTextDecoder = HomeNetworkResponse::savedRouteErrorTextOrNull,
                source = "saved_by_ids",
                warningLogger = warningLogger,
                mapper = { bodyText ->
                    parseSharedSavedItemsByIds(bodyText)
                        ?: throw IllegalStateException("Saved by ids response missing saved list")
                },
            )
        return when (rawResult) {
            is DataResult.Content ->
                if (rawResult.data.isLegacyListFallback) {
                    DataResult.Error(ScreenError(code = "saved_by_ids_unsupported", retryable = false))
                } else {
                    DataResult.Content(rawResult.data.items)
                }
            is DataResult.Empty -> DataResult.Empty(rawResult.reason)
            is DataResult.Error ->
                if (lastResponseCode == 501) {
                    DataResult.Error(ScreenError(code = "saved_by_ids_unsupported", retryable = false))
                } else {
                    rawResult
                }
            is DataResult.NoPermission -> rawResult
        }
    }

    override suspend fun saveMessage(
        serverId: ServerId,
        messageId: MessageId
    ): DataResult<SavedMessageMutationResult> =
        mutateSavedMessage(serverId, messageId, save = true)

    override suspend fun unsaveMessage(
        serverId: ServerId,
        messageId: MessageId
    ): DataResult<SavedMessageMutationResult> =
        mutateSavedMessage(serverId, messageId, save = false)

    override suspend fun checkSavedMessages(
        serverId: ServerId,
        messageIds: List<MessageId>
    ): DataResult<SavedMessageStatusSnapshot> {
        sessionStore.serverContext(serverId) ?: return authRequired()
        val normalizedIds = messageIds.map { it.value.trim() }.filter { it.isNotBlank() }.distinct()
        if (normalizedIds.isEmpty()) return DataResult.Empty(EmptyReason.NoInboxItems)
        val batches = normalizedIds.chunked(SAVED_MESSAGE_CHECK_MAX_BATCH_SIZE)
        if (batches.size == 1) {
            return checkSavedMessagesBatch(serverId, batches.first())
        }
        val mergedSavedIds = LinkedHashSet<MessageId>()
        for (batch in batches) {
            when (val result = checkSavedMessagesBatch(serverId, batch)) {
                is DataResult.Content -> mergedSavedIds.addAll(result.data.savedIds)
                is DataResult.Empty -> Unit
                is DataResult.Error -> return result
                is DataResult.NoPermission -> return result
            }
        }
        return DataResult.Content(SavedMessageStatusSnapshot(mergedSavedIds))
    }

    private suspend fun checkSavedMessagesBatch(
        serverId: ServerId,
        batchIds: List<String>
    ): DataResult<SavedMessageStatusSnapshot> =
        executeInboxLike(
            emptyReason = EmptyReason.NoInboxItems,
            block = {
                networkClient.checkSavedMessages(
                    DataRequestPriority.Visible,
                    buildSharedSavedMessageCheckBody(batchIds),
                    serverId
                )
            },
            errorTextDecoder = HomeNetworkResponse::savedRouteErrorTextOrNull,
            source = "saved_check",
            warningLogger = warningLogger,
            mapper = { bodyText ->
                parseSharedSavedMessageStatus(bodyText)
                    ?: throw IllegalStateException("Saved status response missing savedIds list")
            }
        )

    private suspend fun mutateSavedMessage(
        serverId: ServerId,
        messageId: MessageId,
        save: Boolean
    ): DataResult<SavedMessageMutationResult> {
        sessionStore.serverContext(serverId) ?: return authRequired()
        return executeInboxLike(
            emptyReason = EmptyReason.NoInboxItems,
            block = {
                if (save) {
                    networkClient.saveMessage(
                        DataRequestPriority.Foreground,
                        buildSharedSaveMessageBody(messageId),
                        serverId
                    )
                } else {
                    networkClient.unsaveMessage(DataRequestPriority.Foreground, messageId, serverId)
                }
            },
            errorTextDecoder = HomeNetworkResponse::savedRouteErrorTextOrNull,
            source = if (save) "saved_save_message" else "saved_unsave_message",
            warningLogger = warningLogger,
            mapper = { SavedMessageMutationResult(messageId) }
        )
    }

    private suspend fun load(
        serverId: ServerId,
        limit: Int,
        offset: Int,
        priority: DataRequestPriority = DataRequestPriority.Visible
    ): DataResult<SavedSnapshot> {
        val context = sessionStore.serverContext(serverId) ?: return authRequired()
        return executeInboxLike(
            emptyReason = EmptyReason.NoInboxItems,
            block = { networkClient.saved(priority, limit, offset, serverId) },
            emptyWhen = { it.items.isEmpty() },
            errorTextDecoder = HomeNetworkResponse::savedRouteErrorTextOrNull,
            source = "saved",
            warningLogger = warningLogger,
            mapper = { bodyText ->
                val parsed = parseSharedSavedItems(bodyText)
                    ?: throw IllegalStateException("Saved response missing saved list")
                SavedSnapshot(
                    server = context.server,
                    items = parsed.items,
                    totalCount = parsed.totalCount,
                    hasMore = parsed.hasMore,
                    nextOffset = offset + parsed.rawResultCount
                )
            }
        )
    }
}

class RealSearchRepository(
    private val sessionStore: RaftAuthSessionStore,
    private val networkClient: RaftNetworkClient,
    private val warningLogger: (String) -> Unit = {}
) : SearchRepository {
    override suspend fun search(
        serverId: ServerId,
        query: String,
        offset: Int,
        limit: Int,
        options: SearchQueryOptions,
        cursor: String?
    ): DataResult<SearchSnapshot> {
        val searchQuery = toMessageSearchQuery(query)
        if (searchQuery.isBlank() && !options.hasMeaningfulFilter()) {
            return DataResult.Empty(EmptyReason.NoSearchResults)
        }
        val context = sessionStore.serverContext(serverId) ?: return authRequired()
        return executeInboxLike(
            emptyReason = EmptyReason.NoSearchResults,
            block = {
                networkClient.searchMessages(
                    DataRequestPriority.Visible,
                    searchQuery,
                    limit,
                    offset,
                    cursor,
                    options,
                    serverId
                )
            },
            // A too-broad, not fully scanned, or partial-index empty page stays Content so its
            // explanation (and cursor/note) reaches the store.
            emptyWhen = { it.items.isEmpty() && !it.tooBroad && !it.incomplete && !it.mayLackMessages },
            errorTextDecoder = HomeNetworkResponse::searchRouteErrorTextOrNull,
            errorCodeDecoder = HomeNetworkResponse::searchRouteErrorCodeOrNull,
            source = "search_messages",
            warningLogger = warningLogger,
            mapper = { bodyText ->
                val parsed = parseSharedSearchItems(bodyText)
                    ?: throw IllegalStateException("Search response missing results")
                SearchSnapshot(
                    server = context.server,
                    query = searchQuery,
                    items = parsed.items,
                    totalCount = parsed.items.size,
                    hasMore = parsed.hasMore,
                    // Like the web, the next offset counts the rows the server sent; a cursor
                    // page continues from its own cursor, not from an offset.
                    nextOffset =
                        if (cursor != null && searchWalkCursorApplies(searchQuery)) {
                            null
                        } else {
                            offset + parsed.rawResultCount
                        },
                    nextCursor = parsed.nextCursor?.takeIf { searchWalkCursorApplies(searchQuery) },
                    tooBroad = parsed.tooBroad,
                    relevanceFallback = parsed.relevanceFallback,
                    // Only a walk that can continue from its own cursor is incomplete here: recent,
                    // or relevance answered newest first (web readSearchContinuation, any sort).
                    incomplete = parsed.incomplete && searchWalkCursorApplies(searchQuery),
                    searchedThrough = parsed.searchedThrough.takeIf { parsed.incomplete },
                    mayLackMessages = parsed.mayLackMessages,
                )
            }
        )
    }
}

@Serializable
private data class SavedMessageCheckRequestBody(
    val messageIds: List<String>
)

/**
 * `POST /channels/inbox/done` body (botiverse/slock 1bb70cbeb,
 * routes/channels.ts:1497). Null fields are omitted, never sent as JSON null:
 * the server treats a present `throughActivitySeq` without `frontierSpace` as
 * 412 DONE_FRONTIER_SPACE_REQUIRED.
 */
@Serializable
private data class InboxDoneRequestBody(
    val channelId: String,
    val throughActivitySeq: String? = null,
    val frontierSpace: String? = null
)

private fun buildSharedInboxDoneBody(channelId: ChannelId, frontier: InboxDoneFrontier): String =
    inboxDoneRequestJson.encodeToString(
        when (frontier) {
            InboxDoneFrontier.Legacy -> InboxDoneRequestBody(channelId = channelId.value)
            is InboxDoneFrontier.Storage ->
                InboxDoneRequestBody(
                    channelId = channelId.value,
                    throughActivitySeq = frontier.throughActivitySeq,
                    frontierSpace = InboxDoneFrontierSpaceStorage
                )
        }
    )

private fun buildSharedSavedMessageCheckBody(messageIds: List<String>): String =
    inboxSavedSearchRepositoryJson.encodeToString(SavedMessageCheckRequestBody(messageIds = messageIds))

@Serializable
data class SaveMessageRequestBody(val messageId: String)

fun buildSharedSaveMessageBody(messageId: MessageId): String =
    inboxSavedSearchRepositoryJson.encodeToString(SaveMessageRequestBody(messageId.value))

private data class InboxLikeServerContext(val server: ServerSummary, val accountId: String)

private suspend fun RaftAuthSessionStore.serverContext(serverId: ServerId): InboxLikeServerContext? {
    val session = readSession() ?: return null
    val requestedId = serverId.value.trim().takeIf { it.isNotBlank() } ?: return null
    val server = session.servers.firstOrNull { it.id == requestedId }?.toServerSummary() ?: return null
    return InboxLikeServerContext(server, accountId = session.user.id.trim())
}

private suspend fun <T> executeInboxLike(
    emptyReason: EmptyReason,
    block: suspend () -> HomeNetworkResponse,
    emptyWhen: (T) -> Boolean = { false },
    errorTextDecoder: (HomeNetworkResponse) -> String?,
    source: String,
    errorCodeDecoder: (HomeNetworkResponse) -> String? = { null },
    mapOnDefault: Boolean = true,
    parseDispatcher: CoroutineDispatcher = RaftJsonParseDispatcher,
    diagnosticsLogger: (String) -> Unit = {},
    warningLogger: (String) -> Unit = {},
    /**
     * Task #164: tags a page the server served from its remembered body (`X-Raft-Stale`). A stale
     * page is always Content, even when it has no rows: the store keeps what it showed instead of
     * replacing it with "nothing".
     */
    markStale: ((T, RaftStaleReason, Long?, Long?) -> T)? = null,
    /** What the answer's headers add to it (the `X-Raft-Inbox-Backend` of an Activity read). */
    annotate: ((T, HomeNetworkResponse) -> T)? = null,
    mapper: (String) -> T
): DataResult<T> {
    var statusCode: Int? = null
    return try {
        val response = block()
        statusCode = response.code
        if (!response.isSuccessful) return response.toInboxLikeDataError(errorTextDecoder(response), errorCodeDecoder(response))
        val body = response.bodyText.orEmpty()
        if (body.isBlank()) return DataResult.Empty(emptyReason)
        val result =
            parseResponseBodyWithTrace(
                source = source,
                markerPrefix = "inbox",
                body = body,
                code = response.code,
                hasBody = response.bodyText != null,
                parseOnDefault = mapOnDefault,
                parseDispatcher = parseDispatcher,
                diagnosticsLogger = diagnosticsLogger,
                resultLabel = { parsed -> if (emptyWhen(parsed)) "empty" else "content" },
                parser = { mapper(body) }
            ).let { parsed -> annotate?.invoke(parsed, response) ?: parsed }
        val staleReason = markStale?.let { response.raftStaleReason() }
        when {
            staleReason != null ->
                DataResult.Content(
                    markStale(result, staleReason, response.raftRetryAfterMillis(), response.raftStaleAgeMillis())
                )
            emptyWhen(result) -> DataResult.Empty(emptyReason)
            else -> DataResult.Content(result)
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (exception: Exception) {
        warningLogger(
            "parse_failed source=$source stage=response_or_mapper status=${statusCode ?: "unknown"} exception=${exception::class.simpleName}"
        )
        DataResult.Error(ScreenError(code = "network_parse_failed", retryable = true))
    }
}

private fun authRequired(): DataResult.NoPermission =
    authSessionRequiredResult()

private fun authRequired(serverMessage: String?): DataResult.NoPermission =
    authSessionRequiredResult(serverMessage)

private fun <T> HomeNetworkResponse.toInboxLikeDataError(serverMessage: String?, publicCode: String? = null): DataResult<T> =
    when (code) {
        401 -> authRequired(serverMessage)
        403 ->
            DataResult.NoPermission(
                PermissionBlocker(
                    code = "server_forbidden",
                    requiredCapability = "server_access",
                    serverMessage = serverMessage
                )
            )
        429 ->
            DataResult.Error(
                ScreenError(
                    code = publicCode ?: "http_429",
                    retryable = true,
                    serverMessage = serverMessage,
                    serverCode = RateLimitedErrorCode,
                    retryAfterSeconds = raftRetryAfterSecondsIfOverloadedOrRateLimited(),
                    httpStatus = code
                )
            )
        in 500..599 ->
            DataResult.Error(
                ScreenError(
                    code = publicCode ?: "server_unavailable",
                    retryable = true,
                    serverMessage = serverMessage,
                    serverCode = RwOverloadedErrorCode.takeIf { isRwOverloaded() } ?: RwUnconfiguredErrorCode.takeIf { isRwUnconfigured() },
                    retryAfterSeconds = raftRetryAfterSecondsIfRwOverloaded(),
                    httpStatus = code
                )
            )
        // No answer (`0`: no network, a timeout) or a 408 is worth retrying; any other 4xx is not
        // (#raft-architecture:#81: the Activity list re-reads only a retryable failure).
        else ->
            DataResult.Error(
                ScreenError(
                    code = publicCode ?: "http_$code",
                    retryable = code == 0 || code == 408,
                    serverMessage = serverMessage,
                    serverFields = if (code == 0) mapOf(InboxTransportFailureField to transportFailureKind()) else emptyMap(),
                    httpStatus = code.takeIf { it > 0 }
                )
            )
    }

/**
 * [ScreenError.serverFields] key of an inbox-like read that got no answer (`code = 0`): `timeout` when
 * the request timed out, else `network` (#raft-architecture:#81 diagnostics). Never user-facing.
 */
@RaftCoreInternalApi const val InboxTransportFailureField: String = "transport"

private fun HomeNetworkResponse.transportFailureKind(): String =
    if ("kind=timeout" in transportDiagnostics?.lowercase().orEmpty() ||
        errorBodyText?.lowercase().orEmpty().let { it.startsWith("network_timeout") || "\"network_timeout\"" in it }
    ) {
        "timeout"
    } else {
        "network"
    }

@Serializable
private data class InboxRouteErrorDto(val error: String? = null)

@Serializable
private data class SavedRouteErrorDto(val error: String? = null)

@Serializable
private data class SearchRouteErrorDto(val error: String? = null, val code: String? = null)

private fun HomeNetworkResponse.inboxRouteErrorTextOrNull(): String? =
    inboxLikeRouteErrorTextOrNull(InboxRouteErrorDto.serializer()) { it.error }

private fun HomeNetworkResponse.savedRouteErrorTextOrNull(): String? =
    inboxLikeRouteErrorTextOrNull(SavedRouteErrorDto.serializer()) { it.error }

@RaftCoreInternalApi const val SearchErrorCodeQueryTooBroad: String = "QUERY_TOO_BROAD"
@RaftCoreInternalApi const val SearchErrorCodeRangeTimeout: String = "SEARCH_RANGE_TIMEOUT"
@RaftCoreInternalApi const val SearchErrorCodeTimeout: String = "SEARCH_TIMEOUT"
@RaftCoreInternalApi const val SearchErrorCodeUnavailable: String = "SEARCH_UNAVAILABLE"
@RaftCoreInternalApi const val SearchErrorCodeCursorInvalid: String = "search_cursor_invalid"
@RaftCoreInternalApi const val SearchErrorCodeWordTooLong: String = "search_word_too_long"

/**
 * Web `classifyNextPageFailure` "list_ended" (slock#19844): the server cannot go on with this list,
 * so asking for the same `cursor` page again fails again while a new search works. Only for a page
 * asked for by cursor; an offset page is asked for again.
 */
internal fun isSearchListEndedByCursorPage(errorCode: String): Boolean =
    errorCode == SearchErrorCodeUnavailable || errorCode == SearchErrorCodeCursorInvalid

// Public /api/messages/search contract (botiverse/slock #19259, searchFailure.ts):
// - HTTP 422 with code QUERY_TOO_BROAD -> QUERY_TOO_BROAD
// - HTTP 422 with code SEARCH_TIMEOUT -> SEARCH_RANGE_TIMEOUT (scoped channel timeout; narrow date range)
// - HTTP 503 with code SEARCH_TIMEOUT -> SEARCH_TIMEOUT (unscoped or older-server timeout)
// - HTTP 503 with code SEARCH_UNAVAILABLE and HTTP 400 with code search_cursor_invalid keep their
//   code (slock#19844, see isSearchListEndedByCursorPage)
// - HTTP 400 with code search_word_too_long -> search_word_too_long (slock#20250/#20255: no Retry)
private fun HomeNetworkResponse.searchRouteErrorCodeOrNull(): String? {
    if (code != 400 && code != 422 && code != 503) return null
    val serverCode = inboxLikeRouteErrorTextOrNull(SearchRouteErrorDto.serializer()) { it.code }
        ?: return null
    return when {
        code == 422 && serverCode == SearchErrorCodeQueryTooBroad -> SearchErrorCodeQueryTooBroad
        code == 422 && serverCode == SearchErrorCodeTimeout -> SearchErrorCodeRangeTimeout
        code == 503 && serverCode == SearchErrorCodeTimeout -> SearchErrorCodeTimeout
        code == 503 && serverCode == SearchErrorCodeUnavailable -> SearchErrorCodeUnavailable
        code == 400 && serverCode == SearchErrorCodeCursorInvalid -> SearchErrorCodeCursorInvalid
        code == 400 && serverCode == SearchErrorCodeWordTooLong -> SearchErrorCodeWordTooLong
        else -> null
    }
}

private fun HomeNetworkResponse.searchRouteErrorTextOrNull(): String? =
    inboxLikeRouteErrorTextOrNull(SearchRouteErrorDto.serializer()) { it.error }

private fun <T> HomeNetworkResponse.inboxLikeRouteErrorTextOrNull(
    serializer: kotlinx.serialization.KSerializer<T>,
    text: (T) -> String?
): String? {
    val payload = bodyText?.takeIf { it.isNotBlank() }
        ?: errorBodyText?.takeIf { it.isNotBlank() }
        ?: return null
    return runCatching {
        text(inboxSavedSearchRepositoryJson.decodeFromString(serializer, payload))
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
