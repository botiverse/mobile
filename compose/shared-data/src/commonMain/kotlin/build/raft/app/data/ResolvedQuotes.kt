package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.QuoteBlockStatus
import build.raft.app.model.QuoteBlockStatusKind
import build.raft.app.model.ResolvedInlineQuote
import build.raft.app.model.ServerId
import build.raft.app.reportProjectionRowDropped
import build.raft.app.strictProjectionDiagnosticsLogger
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/*
 * The quotes of a quote reply as the server resolved them for this viewer (botiverse/slock
 * #15536 / #18101 / #18122, `packages/server/src/services/quoteReplyService.ts`
 * `resolveInlineQuotesMapForViewer`, `packages/shared/src/quoteReply.ts`):
 *
 *  - On reads, each message row carries `resolvedQuotes: { "<blockIndex>": { messageId, shortId,
 *    author: { name, type }, createdAt, isPartial } }` and `quoteStatuses: { "<blockIndex>": {
 *    index, msgId, status } }` (`routes/messages.ts`: `GET /messages/channel/:id`,
 *    `/messages/context/:id`, `/messages/sync`, and the sender's own `POST /messages` /
 *    `POST /v2/messages` answer).
 *  - Realtime broadcasts and the sync log's message rows never carry them (per viewer: history
 *    windows and visibility differ), and room broadcasts project every quote block excerpt as a
 *    neutral placeholder (`(quoted message unavailable)`), so such a copy reads its projection
 *    from `GET /messages/:messageId/resolved-quotes` → `{ resolvedQuotes, quoteStatuses, content }`
 *    (`404` for a message this viewer can't see).
 *
 * Field names are exact camelCase. No snake_case fallbacks.
 */

private val resolvedQuotesJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

@Serializable
private data class WireResolvedInlineQuoteAuthor(
    val name: String = "",
    val type: String = "",
)

@Serializable
private data class WireResolvedInlineQuote(
    val messageId: String = "",
    val shortId: String = "",
    val author: WireResolvedInlineQuoteAuthor? = null,
    val createdAt: String = "",
    val isPartial: Boolean = false,
)

@Serializable
private data class WireResolvedQuotesResponse(
    val resolvedQuotes: JsonElement? = null,
    val quoteStatuses: JsonElement? = null,
    val content: String? = null,
)

private val QuoteStatusKinds: Map<String, QuoteBlockStatusKind> =
    mapOf(
        "deleted" to QuoteBlockStatusKind.Deleted,
        "hidden" to QuoteBlockStatusKind.Deleted,
        "edited" to QuoteBlockStatusKind.Edited,
        "unavailable" to QuoteBlockStatusKind.Unavailable,
    )

/**
 * A message row's `quoteStatuses`, entry by entry (web `parseQuoteStatuses`, slock #18122):
 * each entry requires integer `index >= 0` matching its object key, non-empty string `msgId`, and
 * a known status (`"deleted"` / `"hidden"` → [QuoteBlockStatusKind.Deleted], `"edited"` →
 * [QuoteBlockStatusKind.Edited], `"unavailable"` → [QuoteBlockStatusKind.Unavailable]). Malformed
 * entries drop individually with diagnostics, never dropping the message row.
 */
@RaftCoreInternalApi fun decodeQuoteStatuses(
    element: JsonElement?,
    absentMeansNone: Boolean,
    source: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): Map<String, QuoteBlockStatus>? {
    val entries = element as? JsonObject
    if (entries == null) {
        if (element != null && element !is JsonNull) reportProjectionRowDropped(source, "not_object", diagnostics = diagnostics)
        return if (absentMeansNone) emptyMap() else null
    }
    return buildMap {
        for ((key, value) in entries) {
            val row = value as? JsonObject
            val indexPrimitive = row?.get("index") as? JsonPrimitive
            val indexVal =
                indexPrimitive
                    ?.takeIf { !it.isString }
                    ?.intOrNull
                    ?.takeIf { it >= 0 && it.toString() == indexPrimitive.content && it.toString() == key }
            val msgId =
                (row?.get("msgId") as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                    ?.takeIf { it.isNotEmpty() }
            val statusRaw =
                (row?.get("status") as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
            val kind = statusRaw?.let { QuoteStatusKinds[it] }
            if (indexVal == null || msgId == null || kind == null) {
                reportProjectionRowDropped(source, "decode_failed", key.toIntOrNull(), diagnostics)
                continue
            }
            put(key, QuoteBlockStatus(index = indexVal, msgId = msgId, status = kind))
        }
    }
}

/**
 * A message row's `resolvedQuotes`, entry by entry: an entry that doesn't read (no block index, no
 * quoted message) is dropped and logged, the others kept. [absentMeansNone]: the row came from a read
 * that attaches them, so a row without the field resolved none (an empty map); otherwise (a copy
 * that never carries them) its quotes are unknown (null).
 */
@RaftCoreInternalApi fun decodeResolvedInlineQuotes(
    element: JsonElement?,
    absentMeansNone: Boolean,
    source: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): Map<String, ResolvedInlineQuote>? {
    val entries = element as? JsonObject
    if (entries == null) {
        if (element != null && element !is JsonNull) reportProjectionRowDropped(source, "not_object", diagnostics = diagnostics)
        return if (absentMeansNone) emptyMap() else null
    }
    return buildMap {
        for ((key, value) in entries) {
            val blockIndex = key.toIntOrNull()?.takeIf { it >= 0 }
            val wire =
                (value as? JsonObject)?.let { row ->
                    runCatching { resolvedQuotesJson.decodeFromJsonElement(WireResolvedInlineQuote.serializer(), row) }.getOrNull()
                }
            val messageId = wire?.messageId?.trim().orEmpty()
            if (blockIndex == null || wire == null || messageId.isEmpty()) {
                reportProjectionRowDropped(source, "decode_failed", blockIndex, diagnostics)
                continue
            }
            put(
                blockIndex.toString(),
                ResolvedInlineQuote(
                    messageId = messageId,
                    shortId = wire.shortId.trim().lowercase().ifEmpty { messageId.take(8).lowercase() },
                    authorName = wire.author?.name.orEmpty(),
                    authorType = wire.author?.type.orEmpty(),
                    createdAt = wire.createdAt,
                    isPartial = wire.isPartial,
                ),
            )
        }
    }
}

/**
 * Answer of `GET /messages/:messageId/resolved-quotes` (botiverse/slock #18101 / #18122):
 * per-viewer resolved quotes, per-block statuses, and the viewer-projected Markdown [content]
 * (null on older servers or 404).
 */
@RaftCoreInternalApi data class ResolvedQuotesPayload(
    val resolvedQuotes: Map<String, ResolvedInlineQuote> = emptyMap(),
    val quoteStatuses: Map<String, QuoteBlockStatus> = emptyMap(),
    val content: String? = null,
)

/** `GET /messages/:messageId/resolved-quotes` → its resolved quotes, statuses, and projected content; null when unreadable. */
@RaftCoreInternalApi fun parseSharedResolvedQuotesPayload(
    bodyText: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): ResolvedQuotesPayload? {
    val response =
        runCatching { resolvedQuotesJson.decodeFromString(WireResolvedQuotesResponse.serializer(), bodyText) }.getOrNull()
            ?: return null
    val quotes =
        decodeResolvedInlineQuotes(
            element = response.resolvedQuotes,
            absentMeansNone = true,
            source = "rest_resolved_quotes",
            diagnostics = diagnostics,
        ) ?: emptyMap()
    val statuses =
        decodeQuoteStatuses(
            element = response.quoteStatuses,
            absentMeansNone = true,
            source = "rest_resolved_quote_statuses",
            diagnostics = diagnostics,
        ) ?: emptyMap()
    return ResolvedQuotesPayload(
        resolvedQuotes = quotes,
        quoteStatuses = statuses,
        content = response.content,
    )
}

/** `GET /messages/:messageId/resolved-quotes` → its quotes by block index (empty: none resolved); null when the answer doesn't read. */
@RaftCoreInternalApi fun parseSharedResolvedQuotes(
    bodyText: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): Map<String, ResolvedInlineQuote>? =
    parseSharedResolvedQuotesPayload(bodyText, diagnostics)?.resolvedQuotes

@RaftCoreInternalApi interface RaftResolvedQuotesApi {
    /** `GET messages/:messageId/resolved-quotes`, as this viewer on [serverId]. */
    suspend fun resolvedQuotes(serverId: String, messageId: String): HomeNetworkResponse
}

@RaftCoreInternalApi class NetworkRaftResolvedQuotesApi(
    private val networkClient: RaftNetworkClient,
) : RaftResolvedQuotesApi {
    override suspend fun resolvedQuotes(serverId: String, messageId: String): HomeNetworkResponse =
        networkClient.request(
            // An on-screen message's own decoration, like its link previews.
            priority = DataRequestPriority.Visible,
            path = "messages/$messageId/resolved-quotes",
            serverIdOverride = ServerId(serverId),
        )
}

/** web `MAX_HYDRATED_ENTRIES`: the most messages whose quotes are kept. */
@RaftCoreInternalApi const val RESOLVED_QUOTES_MAX_ENTRIES: Int = 250

/** Snapshot of one message's hydrated quote state for a message row. */
@RaftCoreInternalApi data class ResolvedQuotesHydrationSnapshot(
    val payload: ResolvedQuotesPayload? = null,
    val pending: Boolean = false,
    val failed: Boolean = false,
)

/** By [resolvedQuotesKey]: the hydrated quote projection the server resolved for one message's words. */
data class SharedResolvedQuotesState(
    val entries: Map<String, ResolvedQuotesPayload> = emptyMap(),
    /** Keys whose `/resolved-quotes` request is currently in flight. */
    val pendingKeys: Set<String> = emptySet(),
    /** Keys whose last request failed (network / 5xx); cleared on retry or [SharedResolvedQuotesStore.clearAll]. */
    val failedKeys: Set<String> = emptySet(),
    /** Moves on [SharedResolvedQuotesStore.clearAll]: an answer asked for before it is not kept. */
    val generation: Int = 0,
)

/** Per viewer Server, message and its words: an edited message reads its quotes again. */
@RaftCoreInternalApi fun resolvedQuotesKey(serverId: String, messageId: String, content: String): String =
    "$serverId\u0000$messageId\u0000${content.length}:${content.hashCode()}"

/**
 * The quotes of the quote replies on screen that came without them (web `resolvedQuotesHydrationStore`,
 * slock #18122): a live message (`message:new`, `message:updated`), one restored from the sync log,
 * or an already-loaded reply whose quoted target was edited or deleted live. Each message with a
 * same-conversation quote block ([parseMessageQuoteSegments]) is read once per Server and words
 * (or forced via [request] with `force = true` / [refreshQuotesOfChangedMessage]); the answer, `{}`
 * included, is kept in memory for this viewer (no-store, per viewer), the oldest dropped past
 * [maxEntries], and all of it on [clearAll] (sign-out, account or environment switch). A 404 keeps
 * an empty payload; any other failure marks the key failed so an unavailable broadcast placeholder
 * falls back cleanly instead of staying stuck loading, and retries on the next request.
 */
class SharedResolvedQuotesStore @RaftCoreInternalApi constructor(
    private val api: RaftResolvedQuotesApi,
    private val scope: CoroutineScope,
    private val maxEntries: Int = RESOLVED_QUOTES_MAX_ENTRIES,
    private val diagnosticsLogger: (String) -> Unit = {},
) {
    private val mutableState = MutableStateFlow(SharedResolvedQuotesState())
    val state: StateFlow<SharedResolvedQuotesState> = mutableState.asStateFlow()

    private val lock = SynchronizedObject()

    /** Asked and not answered yet, by [resolvedQuotesKey]. */
    private val inFlight = mutableSetOf<String>()

    /** Keys that received a forced refresh while already in flight: asked once more when the current call finishes. */
    private val rerunKeys = mutableSetOf<String>()

    /** The quotes read for [messageId] with [content] in [serverId]; null while not read (yet). */
    fun quotesFor(serverId: String, messageId: String, content: String): Map<String, ResolvedInlineQuote>? =
        mutableState.value.entries[resolvedQuotesKey(serverId, messageId, content)]?.resolvedQuotes

    /** [quotesFor], emitted only when it changes. */
    fun quotesFlow(serverId: String, messageId: String, content: String): Flow<Map<String, ResolvedInlineQuote>?> {
        val key = resolvedQuotesKey(serverId, messageId, content)
        return state.map { it.entries[key]?.resolvedQuotes }.distinctUntilChanged()
    }

    /** Full hydrated quote snapshot (resolvedQuotes, quoteStatuses, projected content, pending/failed) for one row. */
    @RaftCoreInternalApi fun hydrationFor(serverId: String, messageId: String, content: String): ResolvedQuotesHydrationSnapshot =
        mutableState.value.snapshotFor(resolvedQuotesKey(serverId, messageId, content))

    /** [hydrationFor], emitted only when it changes: what a message row collects. */
    @RaftCoreInternalApi fun hydrationFlow(serverId: String, messageId: String, content: String): Flow<ResolvedQuotesHydrationSnapshot> {
        val key = resolvedQuotesKey(serverId, messageId, content)
        return state.map { it.snapshotFor(key) }.distinctUntilChanged()
    }

    /**
     * Reads [messageId]'s quotes unless they are read already (when ![force]) or on their way;
     * nothing for a message without a same-conversation quote block. When [force] is true and a
     * request for the same key is already in flight, queues one follow-up fetch after it completes.
     */
    fun request(serverId: String, messageId: String, content: String, force: Boolean = false) {
        if (serverId.isBlank() || !isQuoteReplyMessageId(messageId) || !hasSameConversationQuoteRef(content)) return
        if (parseMessageQuoteSegments(content).none { it is MessageQuoteSegment.QuoteBlock }) return
        val key = resolvedQuotesKey(serverId, messageId, content)
        if (!force && key in mutableState.value.entries) return
        val started =
            synchronized(lock) {
                if (key in inFlight) {
                    if (force) rerunKeys.add(key)
                    false
                } else {
                    inFlight.add(key)
                    true
                }
            }
        if (!started) return
        val generation = mutableState.value.generation
        mutableState.update { current ->
            if (current.generation != generation) current
            else current.copy(pendingKeys = current.pendingKeys + key, failedKeys = current.failedKeys - key)
        }
        scope.launch {
            var shouldRerun = false
            try {
                read(serverId, messageId, key, generation)
            } finally {
                shouldRerun =
                    synchronized(lock) {
                        inFlight.remove(key)
                        rerunKeys.remove(key)
                    }
                mutableState.update { current ->
                    if (current.generation != generation || key !in current.pendingKeys) current
                    else current.copy(pendingKeys = current.pendingKeys - key)
                }
            }
            if (shouldRerun && mutableState.value.generation == generation) {
                request(serverId = serverId, messageId = messageId, content = content, force = true)
            }
        }
    }

    /**
     * Refreshes hydrated quotes for loaded messages in an open conversation that quote
     * [changedMessageId] (web `refreshQuotesOfChangedMessage`, slock #18122).
     */
    @RaftCoreInternalApi fun refreshQuotesOfChangedMessage(
        serverId: String,
        changedMessageId: String,
        loadedMessages: List<Pair<String, String>>,
    ) {
        if (serverId.isBlank() || changedMessageId.isBlank()) return
        for ((messageId, content) in loadedMessages) {
            if (messageId == changedMessageId || !isQuoteReplyMessageId(messageId) || !hasSameConversationQuoteRef(content)) continue
            val quotesChanged =
                parseMessageQuoteSegments(content).any { segment ->
                    segment is MessageQuoteSegment.QuoteBlock && sameQuoteRef(segment.refId, changedMessageId)
                }
            if (quotesChanged) {
                request(serverId = serverId, messageId = messageId, content = content, force = true)
            }
        }
    }

    /** Drops cached resolved quotes for [messageId] in [serverId] so the next render re-reads them. */
    fun invalidate(serverId: String, messageId: String) {
        if (serverId.isBlank() || messageId.isBlank()) return
        val prefix = "$serverId\u0000$messageId\u0000"
        synchronized(lock) {
            inFlight.removeAll { it.startsWith(prefix) }
            rerunKeys.removeAll { it.startsWith(prefix) }
        }
        mutableState.update { state ->
            val hasEntries = state.entries.keys.any { it.startsWith(prefix) }
            val hasFailed = state.failedKeys.any { it.startsWith(prefix) }
            if (!hasEntries && !hasFailed) return@update state
            state.copy(
                entries = if (hasEntries) state.entries.filterKeys { !it.startsWith(prefix) } else state.entries,
                failedKeys = if (hasFailed) state.failedKeys.filterNotTo(mutableSetOf()) { it.startsWith(prefix) } else state.failedKeys,
            )
        }
    }

    /**
     * Drops every cached resolved-quotes entry on [serverId] that references [quotedMessageId]
     * (e.g. after `message:hidden` or `PUT /api/messages/:id/hidden`), so quoting replies re-read
     * their updated quote status from the server.
     */
    fun invalidateQuotesOf(serverId: String, quotedMessageId: String) {
        if (serverId.isBlank() || quotedMessageId.isBlank()) return
        val serverPrefix = "$serverId\u0000"
        val matchingKeys =
            mutableState.value.entries
                .filter { (key, payload) ->
                    key.startsWith(serverPrefix) &&
                        (
                            payload.resolvedQuotes.values.any { sameQuoteRef(it.messageId, quotedMessageId) } ||
                                payload.quoteStatuses.values.any { sameQuoteRef(it.msgId, quotedMessageId) }
                            )
                }
                .keys
        if (matchingKeys.isEmpty()) return
        synchronized(lock) {
            inFlight.removeAll(matchingKeys)
            rerunKeys.removeAll(matchingKeys)
        }
        mutableState.update { state ->
            val next = state.entries.filterKeys { it !in matchingKeys }
            val nextFailed = state.failedKeys - matchingKeys
            if (next.size == state.entries.size && nextFailed.size == state.failedKeys.size) {
                state
            } else {
                state.copy(entries = next, failedKeys = nextFailed)
            }
        }
    }

    /** Drops every answer (sign-out, account or environment switch). An answer on its way is not kept. */
    fun clearAll() {
        synchronized(lock) {
            inFlight.clear()
            rerunKeys.clear()
        }
        mutableState.update { SharedResolvedQuotesState(generation = it.generation + 1) }
    }

    private suspend fun read(serverId: String, messageId: String, key: String, generation: Int) {
        val response =
            try {
                api.resolvedQuotes(serverId, messageId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                diagnosticsLogger("resolved_quotes_error message=${messageId.take(8)} error=${error::class.simpleName}")
                markFailed(key, generation)
                return
            }
        val payload: ResolvedQuotesPayload? =
            when {
                response.isSuccessful -> response.bodyText?.let { parseSharedResolvedQuotesPayload(it, diagnosticsLogger) }
                // Not a message this viewer can see: its quotes never resolve here.
                response.code == 404 -> ResolvedQuotesPayload()
                else -> null
            }
        if (payload == null) {
            diagnosticsLogger("resolved_quotes_failed message=${messageId.take(8)} code=${response.code}")
            markFailed(key, generation)
            return
        }
        mutableState.update { state ->
            if (state.generation != generation) return@update state
            val entries = LinkedHashMap(state.entries)
            entries.remove(key)
            entries[key] = payload
            while (entries.size > maxEntries) entries.remove(entries.keys.first())
            state.copy(entries = entries, failedKeys = state.failedKeys - key)
        }
    }

    private fun markFailed(key: String, generation: Int) {
        mutableState.update { state ->
            if (state.generation != generation) return@update state
            val nextFailed =
                if (state.failedKeys.size >= maxEntries && key !in state.failedKeys) {
                    (state.failedKeys.drop(1) + key).toSet()
                } else {
                    state.failedKeys + key
                }
            state.copy(failedKeys = nextFailed)
        }
    }
}

private fun SharedResolvedQuotesState.snapshotFor(key: String): ResolvedQuotesHydrationSnapshot =
    ResolvedQuotesHydrationSnapshot(
        payload = entries[key],
        pending = key in pendingKeys,
        failed = key in failedKeys,
    )
