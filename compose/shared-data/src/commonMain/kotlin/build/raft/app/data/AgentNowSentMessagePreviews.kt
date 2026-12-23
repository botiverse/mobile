package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.markdown.markdownToUnformattedPreviewTextOrNull
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Where a turn's last sent message lives, as far as one line in the Now Card says it
 * (`SentMessagePlace` in `packages/web/src/components/agent/useSentMessagePreviews.ts`, `slock#19515`):
 * a DM, or the channel (for a reply thread or task conversation, the parent channel it lives in).
 */
@RaftCoreInternalApi sealed interface SentMessagePlace {
    data object Dm : SentMessagePlace

    data class Channel(
        val id: String,
        val name: String,
        val loungeAgentId: String? = null,
    ) : SentMessagePlace
}

/**
 * Rendered data for a finished turn's last readable sent message (`slock#19515` + `slock#19525`):
 * [plainText] is already guaranteed to contain at least one visible character (unformatted plain text).
 */
@RaftCoreInternalApi data class SentMessagePreview(
    val plainText: String,
    /** Null when the place cannot be named: [plainText] still renders alone without `" · "`. */
    val place: SentMessagePlace?,
)

/**
 * Process-wide local message-delete overlay (`useLocalMessageDeletes` parity, `slock#19515`):
 * records messages deleted for me or pending Delete-for-everyone (restored immediately on Undo) so
 * the Now Card drops the preview as soon as the viewer deletes the message in another surface.
 */
@RaftCoreInternalApi data class RaftLocalMessageDeleteOverlayState(
    val hiddenForMe: Set<String> = emptySet(),
    val forEveryone: Set<String> = emptySet(),
) {
    fun isLocallyDeleted(messageId: String): Boolean =
        messageId in hiddenForMe || messageId in forEveryone
}

@RaftCoreInternalApi class RaftLocalMessageDeleteOverlay {
    private val _state = MutableStateFlow(RaftLocalMessageDeleteOverlayState())
    val state: StateFlow<RaftLocalMessageDeleteOverlayState> = _state.asStateFlow()

    fun markHiddenForMe(messageId: String) {
        val clean = messageId.trim().takeIf { it.isNotEmpty() } ?: return
        _state.update { current ->
            if (clean in current.hiddenForMe) current else current.copy(hiddenForMe = current.hiddenForMe + clean)
        }
    }

    fun markPendingForEveryone(messageId: String) {
        val clean = messageId.trim().takeIf { it.isNotEmpty() } ?: return
        _state.update { current ->
            if (clean in current.forEveryone) current else current.copy(forEveryone = current.forEveryone + clean)
        }
    }

    fun clearPending(messageId: String) {
        val clean = messageId.trim().takeIf { it.isNotEmpty() } ?: return
        _state.update { current ->
            if (clean !in current.hiddenForMe && clean !in current.forEveryone) {
                current
            } else {
                current.copy(
                    hiddenForMe = current.hiddenForMe - clean,
                    forEveryone = current.forEveryone - clean,
                )
            }
        }
    }

    fun clearAll() {
        if (_state.value.hiddenForMe.isNotEmpty() || _state.value.forEveryone.isNotEmpty()) {
            _state.value = RaftLocalMessageDeleteOverlayState()
        }
    }
}

/** A preview older than this is read again once turns reload (web `PREVIEW_REREAD_MS = 30_000`). */
@RaftCoreInternalApi const val AGENT_NOW_SENT_PREVIEW_REREAD_MS: Long = 30_000L

/** Minimal conversation identity used to resolve a message's [SentMessagePlace]. */
@RaftCoreInternalApi data class AgentNowConversationPlaceInfo(
    val id: String,
    val isDm: Boolean,
    val isSubConversation: Boolean,
    val name: String?,
    val parentChannelId: String?,
    val loungeAgentId: String? = null,
)

@Serializable
private data class ChannelPlaceWireDto(
    val id: String? = null,
    val type: String? = null,
    val name: String? = null,
    val parentChannelId: String? = null,
    val loungeAgentId: String? = null,
)

@Serializable
private data class ChannelPlaceEnvelopeDto(
    val channel: ChannelPlaceWireDto? = null,
)

private val channelPlaceJson = Json { ignoreUnknownKeys = true }

@RaftCoreInternalApi fun parseAgentNowConversationPlaceInfo(bodyText: String): AgentNowConversationPlaceInfo? {
    val dto =
        runCatching {
            val wrapped = channelPlaceJson.decodeFromString(ChannelPlaceEnvelopeDto.serializer(), bodyText)
            wrapped.channel ?: channelPlaceJson.decodeFromString(ChannelPlaceWireDto.serializer(), bodyText)
        }.getOrNull() ?: return null
    val id = dto.id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val normalizedType = dto.type?.trim()?.lowercase().orEmpty()
    val isDm = normalizedType == "dm"
    val isSub = normalizedType == "thread" || normalizedType == "task"
    return AgentNowConversationPlaceInfo(
        id = id,
        isDm = isDm,
        isSubConversation = isSub,
        name = dto.name?.trim()?.takeIf { it.isNotEmpty() },
        parentChannelId = dto.parentChannelId?.trim()?.takeIf { it.isNotEmpty() },
        loungeAgentId = dto.loungeAgentId?.trim()?.takeIf { it.isNotEmpty() },
    )
}

@RaftCoreInternalApi fun SharedConversationDirectoryProjection.toAgentNowConversationPlaceInfo(): AgentNowConversationPlaceInfo {
    val kind = channelKind.trim().lowercase()
    val isDm = conversationKind == ConversationKind.DirectMessage || kind == "dm"
    val isSub = kind == "thread" || kind == "task" || surfaceKind.equals("ReplyThread", ignoreCase = true) ||
        surfaceKind.equals("TaskConversation", ignoreCase = true)
    return AgentNowConversationPlaceInfo(
        id = canonicalChannelId,
        isDm = isDm,
        isSubConversation = isSub,
        name = title.trim().takeIf { it.isNotEmpty() },
        parentChannelId = parentChannelId?.trim()?.takeIf { it.isNotEmpty() },
        loungeAgentId = loungeAgentId?.trim()?.takeIf { it.isNotEmpty() },
    )
}

/**
 * Resolves [SentMessagePlace] for [channelId]: prefers [lookupLocal] (conversation directory),
 * falls back to [fetchRemote] (`GET /channels/:id`), and unwraps thread/task sub-conversations to
 * their parent channel or DM (web `placeOf` in `useSentMessagePreviews.ts`).
 */
@RaftCoreInternalApi suspend fun resolveSentMessagePlace(
    channelId: String?,
    lookupLocal: (String) -> AgentNowConversationPlaceInfo?,
    fetchRemote: suspend (String) -> AgentNowConversationPlaceInfo?,
): SentMessagePlace? {
    val cleanId = channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val conv =
        lookupConversationWithFallback(cleanId, lookupLocal, fetchRemote)
            ?: return null
    val target =
        if (conv.isSubConversation) {
            val parentId = conv.parentChannelId?.takeIf { it.isNotBlank() } ?: return null
            lookupConversationWithFallback(parentId, lookupLocal, fetchRemote) ?: return null
        } else {
            conv
        }
    if (target.isDm) return SentMessagePlace.Dm
    val name = target.name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return SentMessagePlace.Channel(
        id = target.id,
        name = name,
        loungeAgentId = target.loungeAgentId,
    )
}

private suspend fun lookupConversationWithFallback(
    id: String,
    lookupLocal: (String) -> AgentNowConversationPlaceInfo?,
    fetchRemote: suspend (String) -> AgentNowConversationPlaceInfo?,
): AgentNowConversationPlaceInfo? {
    val local = lookupLocal(id)
    if (local != null && (!local.isSubConversation || !local.parentChannelId.isNullOrBlank())) {
        return local
    }
    return try {
        fetchRemote(id) ?: local
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Throwable) {
        local
    }
}

/**
 * Fetches `GET /channels/:id` at [DataRequestPriority.Background] for sent-message place lookup.
 */
@RaftCoreInternalApi suspend fun fetchAgentNowConversationPlaceInfo(
    networkClient: RaftNetworkClient,
    serverId: String?,
    channelId: String,
): AgentNowConversationPlaceInfo? {
    val cleanId = channelId.trim().takeIf { it.isNotEmpty() } ?: return null
    val response =
        networkClient.request(
            priority = DataRequestPriority.Background,
            path = "channels/$cleanId",
            serverIdOverride = serverId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId),
        )
    val body = response.bodyText?.takeIf { response.isSuccessful && it.isNotBlank() } ?: return null
    return parseAgentNowConversationPlaceInfo(body)
}

/**
 * Asks for each conversation at most once in [rereadIntervalMillis], answered or failed, however
 * often the turns reload (web `conversationLoader`): served previews resolve their place on every
 * reload. Confined to [scope]'s dispatcher, like the reader.
 */
@RaftCoreInternalApi class AgentNowConversationPlaceLoader(
    private val scope: CoroutineScope,
    private val fetchRemote: suspend (String) -> AgentNowConversationPlaceInfo?,
    private val nowMillis: () -> Long = ::defaultNowMillis,
    private val rereadIntervalMillis: Long = AGENT_NOW_SENT_PREVIEW_REREAD_MS,
) {
    private class Load(val atMillis: Long, val answer: Deferred<AgentNowConversationPlaceInfo?>)

    private val loads = mutableMapOf<String, Load>()

    suspend fun load(id: String): AgentNowConversationPlaceInfo? {
        val now = nowMillis()
        loads[id]?.takeIf { now - it.atMillis < rereadIntervalMillis }?.let { return it.answer.await() }
        // In [scope], not the caller: a superseded preview must not cancel a load others wait on.
        val answer =
            scope.async {
                try {
                    fetchRemote(id)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    null
                }
            }
        loads[id] = Load(now, answer)
        return answer.await()
    }
}

/**
 * Reads and maintains plain-text previews for finished turns' last sent messages in the Agent
 * Profile Now Card (`PreviewReader` in `useSentMessagePreviews.ts`, `slock#19515` + `slock#19525`).
 *
 * Confinement: [follow], [onMessageChanged], and [clear] run on [scope]'s dispatcher.
 * - Takes a message at the words its turn brings ([AgentActivityTurn.sentMessagePreviews], `slock#19785`)
 *   on every reload, with no read; one an event edited or deleted is read by id from then on, as
 *   turns answered before the event may still bring the old words.
 * - Reads each other due `turn.lastSentMessageId` at most once every [rereadIntervalMillis] (30 s).
 * - Schedules a single makeup timer when a reload arrives before the 30 s window expires so a
 *   reply deleted right before the agent goes idle still leaves its line.
 * - Fences overlapping reads per message id with a monotonic copy counter (`copies`).
 * - Drops retracted/hidden/4xx-refused/wordless messages permanently (`Long.MAX_VALUE`), while
 *   retaining existing previews across transient read errors and retrying on the next reload.
 * - After a 429 leaves that message alone for [messageContextRateLimitWaitMillis], keeping its preview
 *   (#proj-mobile:#737; web still asks again with the next turns).
 * - Re-reads immediately if a live edit lands while the first read is in flight or turns a
 *   previously wordless message into one with visible words.
 */
@RaftCoreInternalApi class AgentSentMessagePreviewReader(
    private val scope: CoroutineScope,
    private val loadReply: suspend (MessageId) -> AgentActivityTurnReply,
    private val resolvePlace: suspend (String?) -> SentMessagePlace?,
    private val nowMillis: () -> Long = ::defaultNowMillis,
    private val rereadIntervalMillis: Long = AGENT_NOW_SENT_PREVIEW_REREAD_MS,
) {
    private val _previews = MutableStateFlow<Map<MessageId, SentMessagePreview>>(emptyMap())
    val previews: StateFlow<Map<MessageId, SentMessagePreview>> = _previews.asStateFlow()

    /**
     * When each message id was last read:
     * - [Long.MAX_VALUE] = permanently refused, retracted, or wordless (never re-read unless edited with words).
     * - [Long.MIN_VALUE] = updated by a live event; eligible for immediate re-read on the next turn reload.
     */
    private val readAt = mutableMapOf<MessageId, Long>()
    /** When a message answered 429 may be read again; no reload or edit reads it sooner. */
    private val rateLimitedUntil = mutableMapOf<MessageId, Long>()
    private val copies = mutableMapOf<MessageId, Long>()
    private val shown = mutableSetOf<MessageId>()
    /** The ids an event edited or deleted, shown or not (web `changedIds`). */
    private val changedIds = mutableSetOf<MessageId>()
    private val activeReads = mutableMapOf<MessageId, Job>()
    private var makeupJob: Job? = null
    private var latestTurns: List<AgentActivityTurn> = emptyList()
    private var disposed: Boolean = false

    fun follow(turns: List<AgentActivityTurn>) {
        if (disposed) return
        latestTurns = turns
        makeupJob?.cancel()
        makeupJob = null
        takeServed(turns)
        readDue(turns)
    }

    /**
     * Live `message:updated` / `message:hidden` signal (`PreviewReader.changed` in `slock#19515`):
     * updates an already-tracked message in place, drops it if retracted/wordless, or triggers an
     * immediate re-read if an edit arrives before the first read settled.
     */
    fun onMessageChanged(
        messageId: MessageId,
        content: String?,
        metadata: Map<String, String> = emptyMap(),
        retracted: Boolean = false,
    ) {
        if (disposed) return
        val plain = content?.let { markdownToUnformattedPreviewTextOrNull(it, metadata) }
        val gone = retracted || (content != null && plain == null)
        if (!gone && content == null) return
        changedIds.add(messageId)
        if (messageId !in readAt) return
        if (!gone && messageId !in shown) {
            // An edit landed while the first read was in flight, or a previously wordless message
            // gained words: re-read right away (superseding any earlier copy), or once a 429's wait is over.
            if (rateLimitWaitMillis(messageId, nowMillis()) > 0L) {
                readAt[messageId] = Long.MIN_VALUE
                readDue(latestTurns)
            } else {
                launchRead(messageId)
            }
            return
        }
        nextCopy(messageId)
        activeReads.remove(messageId)?.cancel()
        readAt[messageId] = if (gone) Long.MAX_VALUE else Long.MIN_VALUE
        if (gone) {
            shown.remove(messageId)
            _previews.update { current ->
                if (messageId !in current) current else current - messageId
            }
        } else if (plain != null) {
            _previews.update { current ->
                val existing = current[messageId] ?: return@update current
                if (existing.plainText == plain) current else current + (messageId to existing.copy(plainText = plain))
            }
        }
    }

    fun clear() {
        disposed = true
        makeupJob?.cancel()
        makeupJob = null
        activeReads.values.forEach { it.cancel() }
        activeReads.clear()
        readAt.clear()
        rateLimitedUntil.clear()
        copies.clear()
        shown.clear()
        changedIds.clear()
        latestTurns = emptyList()
        _previews.value = emptyMap()
    }

    /** What the turn brings for its last message, unless that changed since. */
    private fun servedPreview(turn: AgentActivityTurn, id: MessageId): AgentActivitySentMessagePreview? =
        if (id in changedIds) null else turn.sentMessagePreviews.firstOrNull { it.id == id }

    private fun takeServed(turns: List<AgentActivityTurn>) {
        for (turn in turns) {
            val id = turn.lastSentMessageId ?: continue
            val served = servedPreview(turn, id) ?: continue
            launchCopy(id) { served.toReply() }
        }
    }

    private fun readDue(turns: List<AgentActivityTurn>) {
        if (disposed) return
        val now = nowMillis()
        var maxWait = 0L
        var maxRateLimitWait = 0L
        val seenIds = mutableSetOf<MessageId>()
        for (turn in turns) {
            val id = turn.lastSentMessageId ?: continue
            if (servedPreview(turn, id) != null || !seenIds.add(id)) continue
            val last = readAt[id]
            if (last == Long.MAX_VALUE) continue
            val dueIn =
                when (last) {
                    null, Long.MIN_VALUE -> 0L
                    else -> (last + rereadIntervalMillis) - now
                }
            val rateLimitWait = rateLimitWaitMillis(id, now)
            if (rateLimitWait > 0L) {
                maxRateLimitWait = maxOf(maxRateLimitWait, rateLimitWait, dueIn)
            } else if (dueIn <= 0L) {
                launchRead(id)
            } else if (dueIn > maxWait) {
                maxWait = dueIn
            }
        }
        // A 429's wait may be minutes: it must not hold back the others' makeup read, whose own readDue schedules it.
        val makeupWait = if (maxWait > 0L) maxWait else maxRateLimitWait
        if (makeupWait > 0L) {
            makeupJob?.cancel()
            makeupJob =
                scope.launch {
                    delay(makeupWait)
                    if (!disposed) {
                        readDue(latestTurns)
                    }
                }
        }
    }

    private fun rateLimitWaitMillis(id: MessageId, now: Long): Long =
        rateLimitedUntil[id]?.let { until -> (until - now).coerceAtLeast(0L) } ?: 0L

    private fun launchRead(id: MessageId) {
        rateLimitedUntil.remove(id)
        launchCopy(id) { loadReply(id) }
    }

    private fun launchCopy(id: MessageId, load: suspend () -> AgentActivityTurnReply) {
        val copy = nextCopy(id)
        readAt[id] = nowMillis()
        activeReads.remove(id)?.cancel()
        activeReads[id] =
            scope.launch {
                val reply =
                    try {
                        load()
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        AgentActivityTurnReply.Failed
                    }
                if (disposed || copies[id] != copy) return@launch
                when (reply) {
                    AgentActivityTurnReply.Failed -> {
                        // Passing failure: keep any already-shown preview and retry on the next reload.
                        readAt.remove(id)
                        return@launch
                    }
                    is AgentActivityTurnReply.RateLimited -> {
                        // Keep any already-shown preview; the wait is never shorter than the re-read floor.
                        rateLimitedUntil[id] =
                            nowMillis() + maxOf(rereadIntervalMillis, messageContextRateLimitWaitMillis(reply.retryAfterMillis))
                        return@launch
                    }
                    AgentActivityTurnReply.Unavailable -> {
                        markGone(id)
                    }
                    is AgentActivityTurnReply.Loaded -> {
                        val plain = markdownToUnformattedPreviewTextOrNull(reply.content)
                        if (plain == null) {
                            markGone(id)
                            return@launch
                        }
                        val place =
                            try {
                                resolvePlace(reply.channelId)
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (_: Throwable) {
                                null
                            }
                        if (disposed || copies[id] != copy) return@launch
                        shown.add(id)
                        _previews.update { current ->
                            current + (id to SentMessagePreview(plainText = plain, place = place))
                        }
                    }
                }
            }
    }

    private fun markGone(id: MessageId) {
        shown.remove(id)
        readAt[id] = Long.MAX_VALUE
        _previews.update { current ->
            if (id !in current) current else current - id
        }
    }

    private fun nextCopy(id: MessageId): Long {
        val next = (copies[id] ?: 0L) + 1L
        copies[id] = next
        return next
    }
}
