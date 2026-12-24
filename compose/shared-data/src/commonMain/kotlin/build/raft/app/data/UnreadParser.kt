package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.data.generated.MarkConversationUnreadResponseDto
import build.raft.app.data.generated.ReadMutationPendingResponseDto
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerSummary
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Typed parsers for unread/read-receipt routes.
 *
 * Server contracts (`packages/server/src/routes/channels.ts`):
 *  - GET  /api/channels/unread?summary=1       → [ChannelUnreadSummaryWireDto]
 *  - POST /api/channels/:id/read               → `{ ok }`
 *  - POST /api/channels/:id/read-all           → `{ ok, seq }`
 *  - POST /api/channels/:id/unread             → generated [MarkConversationUnreadResponseDto]
 *                                                 (`{ ok, unreadCount, maxReadSeq, readStateVersion, markedUnread, outcome? }`)
 *  - POST /api/channels/inbox/read-all         → `{ ok, markedCount }`
 *
 * Field names are exact camelCase. No snake_case fallbacks, no nested
 * `data` wrapper sniffing.
 */
private val unreadJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

@Serializable
private data class WireReadReceipt(
    val channelId: String? = null,
    val seq: Long? = null,
    val readStateVersion: Long? = null,
    val maxReadSeq: Long? = null,
    val unreadCount: Int = 0,
    val changed: Boolean = true,
    val ok: Boolean = true,
    val markedCount: Int = 0,
    val scopes: List<WireReadStateAckScope> = emptyList(),
)

@Serializable
private data class WireReadStateAckScope(
    val scopeId: String? = null,
    val readStateVersion: Long? = null,
    val maxReadSeq: Long? = null,
)

/**
 * The query that selects the sidebar summary shape of `GET /api/channels/unread`. Every Mobile caller
 * asks for the summary; the bare `{[channelId]: number}` map is not parsed anywhere.
 */
@RaftCoreInternalApi val CHANNEL_UNREAD_SUMMARY_QUERY: List<Pair<String, String>> = listOf("summary" to "1")

/**
 * `readState` of one summary entry or Activity row: botiverse/slock
 * `packages/shared/src/inboxScopeReadFrontier.ts` `InboxScopeReadFrontier` (`{kind:"absent"} |
 * {kind:"corrupt"} | {kind:"present", readStateVersion, maxReadSeq: string, latestActivity:
 * {messageId, seq: string} | null, markedUnread?: true}`). Home reads its read cursors from the
 * read-state path; from here it takes only [markedUnread].
 */
@Serializable
data class ChannelUnreadSummaryReadStateWireDto(
    val kind: String,
    val readStateVersion: Long? = null,
    val maxReadSeq: String? = null,
    val latestActivity: ChannelUnreadSummaryLatestActivityWireDto? = null,
    /**
     * botiverse/slock #11795: the person marked the conversation unread and nothing countable is
     * unread ("unread, no number"). Present only when true; absent means not marked.
     */
    val markedUnread: Boolean? = null,
) {
    /** Marked unread: a present frontier that says so. Absent / corrupt frontiers are never marked. */
    val isMarkedUnread: Boolean
        get() = kind == "present" && markedUnread == true
}

@Serializable
data class ChannelUnreadSummaryLatestActivityWireDto(
    val messageId: String,
    val seq: String,
)

/**
 * One value of `channels` — server `channelService.ts` `ChannelUnreadSummaryEntry`
 * (web `messageStore.ts` `UnreadSummaryWireEntry`). Keys cover channels, DMs and followed threads.
 * [parentChannelId] is set only on followed-thread rows with unread replies.
 */
@Serializable
data class ChannelUnreadSummaryEntryWireDto(
    val unreadCount: Int,
    val hasMention: Boolean,
    val hasAnyMention: Boolean,
    val readState: ChannelUnreadSummaryReadStateWireDto? = null,
    val hasNew: Boolean? = null,
    val parentChannelId: String? = null,
)

/** One value of `threadUnread` — server `channelService.ts` `ThreadUnreadByParent`. */
@Serializable
data class ThreadUnreadByParentWireDto(
    val count: Int,
    val hasMention: Boolean,
)

/**
 * `GET /api/channels/unread?summary=1` body (`routes/channels.ts` `/unread`):
 * `{ channels: Record<id, ChannelUnreadSummaryEntry>, threadUnread: ThreadUnreadByParent, stale? }`.
 * Both maps are required, so the bare count map is a contract mismatch, not an empty summary.
 */
@Serializable
data class ChannelUnreadSummaryWireDto(
    val channels: Map<String, ChannelUnreadSummaryEntryWireDto>,
    val threadUnread: Map<String, ThreadUnreadByParentWireDto>,
    /** Set when the server answered from its overload cache. */
    val stale: Boolean = false,
)

/** A followed thread with unread replies, folded onto [parentChannelId] for the Home row mark. */
@Serializable
data class HomeFollowedThreadUnread(
    val parentChannelId: ChannelId,
    val unreadCount: Int,
    val hasMention: Boolean = false,
)

/** Web `ParentThreadUnread`: followed threads under one channel with unread replies (threads, not replies). */
data class HomeParentThreadUnread(
    val count: Int,
    val hasMention: Boolean,
)

/** Domain projection of [ChannelUnreadSummaryWireDto]. */
data class ChannelUnreadSummary(
    /** Every summary entry's exact count, zero included (key presence = the server reported the scope). */
    val unreadCounts: Map<ChannelId, Int>,
    /** Scopes whose unread messages mention the user (`hasMention`). */
    val mentionedChannelIds: Set<ChannelId>,
    /** Followed threads with unread replies, keyed by thread channel id value. */
    val followedThreadUnread: Map<String, HomeFollowedThreadUnread>,
    /** The server's own fold of [followedThreadUnread] (`threadUnread`). */
    val threadUnreadByParent: Map<ChannelId, HomeParentThreadUnread>,
    /** Task #164: served from the server's remembered summary (`X-Raft-Stale`); may be old. */
    val stale: Boolean = false,
    /**
     * Scopes marked unread with nothing countable (`readState.markedUnread`, botiverse/slock #11795),
     * by channel id value: shown unread with a dot and no number. Never in [unreadCounts]' totals.
     */
    val markedUnreadIds: Set<String> = emptySet(),
    /**
     * Not-joined public channels with messages past the cursor (`hasNew: true`), by channel id value.
     * They have no exact count (`unreadCount` 0): the Home row shows the quiet new dot (web `newFlags`).
     */
    val newMessageIds: Set<String> = emptySet(),
    /**
     * Newest message per scope (`readState.latestActivity.seq`), by channel id value. Missing when the
     * scope has no read cursor or no usable frontier, which says nothing about what is unread.
     */
    val latestActivitySeqs: Map<String, Long> = emptyMap(),
    /** Each scope's read state with a cursor (`readState.kind == "present"`), by channel id value. */
    val readFrontiers: Map<String, ReadReceiptFrontier> = emptyMap(),
)

private fun ChannelUnreadSummaryReadStateWireDto?.toReadReceiptFrontier(): ReadReceiptFrontier? {
    if (this == null || kind != "present") return null
    val readSeq = maxReadSeq?.toLongOrNull() ?: return null
    return ReadReceiptFrontier(readSeq, readStateVersion, isMarkedUnread)
}

fun ChannelUnreadSummaryWireDto.toChannelUnreadSummary(): ChannelUnreadSummary {
    val unreadCounts = LinkedHashMap<ChannelId, Int>()
    val mentioned = LinkedHashSet<ChannelId>()
    val threads = LinkedHashMap<String, HomeFollowedThreadUnread>()
    val marked = LinkedHashSet<String>()
    val newMessages = LinkedHashSet<String>()
    val latestActivitySeqs = LinkedHashMap<String, Long>()
    val readFrontiers = LinkedHashMap<String, ReadReceiptFrontier>()
    for ((key, entry) in channels) {
        val id = key.trim().takeIf { it.isNotEmpty() }?.let(::ChannelId) ?: continue
        val count = entry.unreadCount.coerceAtLeast(0)
        unreadCounts[id] = count
        if (entry.hasMention) mentioned += id
        if (entry.readState?.isMarkedUnread == true) marked += id.value
        if (entry.hasNew == true) newMessages += id.value
        entry.readState
            ?.takeIf { it.kind == "present" }
            ?.latestActivity
            ?.seq
            ?.toLongOrNull()
            ?.let { seq -> latestActivitySeqs[id.value] = seq }
        entry.readState.toReadReceiptFrontier()?.let { frontier -> readFrontiers[id.value] = frontier }
        val parent = entry.parentChannelId?.trim()?.takeIf { it.isNotEmpty() }
        if (parent != null && count > 0) {
            threads[id.value] = HomeFollowedThreadUnread(ChannelId(parent), count, entry.hasMention)
        }
    }
    return ChannelUnreadSummary(
        unreadCounts = unreadCounts,
        mentionedChannelIds = mentioned,
        followedThreadUnread = threads,
        threadUnreadByParent =
            threadUnread
                .mapNotNull { (key, value) ->
                    key.trim().takeIf { it.isNotEmpty() }?.let { ChannelId(it) to HomeParentThreadUnread(value.count, value.hasMention) }
                }
                .toMap(),
        markedUnreadIds = marked,
        newMessageIds = newMessages,
        latestActivitySeqs = latestActivitySeqs,
        readFrontiers = readFrontiers,
    )
}

/**
 * Server `summarizeThreadUnreadByParent` / web `groupThreadUnreadByParent`: per parent channel, how many
 * followed threads have unread replies and whether one of them has an unread mention.
 */
fun Map<String, HomeFollowedThreadUnread>.foldThreadUnreadByParent(): Map<ChannelId, HomeParentThreadUnread> {
    if (isEmpty()) return emptyMap()
    val byParent = LinkedHashMap<ChannelId, HomeParentThreadUnread>()
    for (thread in values) {
        if (thread.unreadCount <= 0) continue
        val current = byParent[thread.parentChannelId]
        byParent[thread.parentChannelId] =
            HomeParentThreadUnread(
                count = (current?.count ?: 0) + 1,
                hasMention = current?.hasMention == true || thread.hasMention,
            )
    }
    return byParent
}

/** Parse `/api/channels/unread?summary=1`; null on contract mismatch (including the bare count map). */
fun parseChannelUnreadSummary(bodyText: String): ChannelUnreadSummary? = runCatching {
    unreadJson.decodeFromString(ChannelUnreadSummaryWireDto.serializer(), bodyText).toChannelUnreadSummary()
}.getOrNull()

/**
 * The read state per scope from `/api/channels/unread?summary=1`, for deciding a replay. Null when the
 * body is a remembered one (`stale`) or does not match the contract: neither says what is true now.
 */
@RaftCoreInternalApi fun parseFreshReadFrontiers(bodyText: String): Map<ChannelId, ReadReceiptFrontier>? =
    runCatching {
        val summary = unreadJson.decodeFromString(ChannelUnreadSummaryWireDto.serializer(), bodyText)
        if (summary.stale) return@runCatching null
        summary.toChannelUnreadSummary().readFrontiers.mapKeys { (id, _) -> ChannelId(id) }
    }.getOrNull()

/**
 * Parse `/api/channels/unread?summary=1` into the per-scope counts. Returns null on contract mismatch so
 * the caller can collapse to `DataResult.Error`.
 */
fun parseChannelUnreadSnapshot(
    bodyText: String,
    server: ServerSummary,
): ChannelUnreadSnapshot? {
    val summary = parseChannelUnreadSummary(bodyText) ?: return null
    return ChannelUnreadSnapshot(
        server = server.copy(unreadCount = summary.unreadCounts.values.sum()),
        unreadCounts = summary.unreadCounts,
    )
}

/**
 * Parse a read-receipt mutation response. `fallbackChannelId` / `fallbackSeq`
 * cover the inbox-read-all case where the server omits those fields.
 */
fun parseReadReceiptResult(
    bodyText: String,
    fallbackChannelId: ChannelId? = null,
    fallbackSeq: Long? = null,
): ReadReceiptResult? = runCatching {
    val decoded = unreadJson.decodeFromString(WireReadReceipt.serializer(), bodyText)
    if (decoded.ok) {
        ReadReceiptResult(
            channelId = decoded.channelId?.let(::ChannelId) ?: fallbackChannelId,
            seq = decoded.seq ?: fallbackSeq,
            readStateVersion = decoded.readStateVersion,
            maxReadSeq = decoded.maxReadSeq ?: decoded.seq,
            scopes =
                decoded.scopes.mapNotNull { scope ->
                    scope.scopeId?.takeIf { it.isNotBlank() }?.let { channelId ->
                        ReadStateV1AckScope(ChannelId(channelId), scope.readStateVersion, scope.maxReadSeq)
                    }
                },
            unreadCount = decoded.unreadCount,
            changed = decoded.changed,
        )
    } else {
        null
    }
}.getOrNull()

/**
 * Parse a `POST /api/channels/:id/unread` answer through the contract DTO generated from the slock
 * OpenAPI artifact (`readState` module, [MarkConversationUnreadResponseDto]). Null on contract
 * mismatch (including `ok: false`) so the caller collapses it to an error.
 *
 * A 202 [ReadMutationPendingResponseDto] (admitted, result not known yet) is a pending result
 * ([ReadReceiptResult.markUnreadPending], read as [MarkUnreadOutcome.Pending]): no count, no mark, no
 * outcome; the `read_state:updated` that follows decides (Tenny, #proj-mobile:#70).
 */
fun parseMarkConversationUnreadResult(bodyText: String, channelId: ChannelId): ReadReceiptResult? {
    val answer = runCatching {
        unreadJson.decodeFromString(MarkConversationUnreadResponseDto.serializer(), bodyText)
    }.getOrNull()
    if (answer != null) {
        if (!answer.ok) return null
        return ReadReceiptResult(
            channelId = channelId,
            readStateVersion = answer.readStateVersion,
            maxReadSeq = answer.maxReadSeq,
            // A seq distance, not a message count; clamped only so it fits the shared Int field.
            unreadCount = answer.unreadCount.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            changed = true,
            markedUnread = answer.markedUnread,
            serverMarkUnreadOutcome = answer.outcome,
        )
    }
    return runCatching {
        unreadJson.decodeFromString(ReadMutationPendingResponseDto.serializer(), bodyText)
        ReadReceiptResult(channelId = channelId, changed = true, markUnreadPending = true)
    }.getOrNull()
}

/**
 * Parse a `POST /api/channels/inbox/read-all` answer (`#triage:#988`).
 *
 * A `202` [ReadMutationPendingResponseDto] (`status = "admitted"`, `outcome = "unknown"`, carrying
 * `mutationId` / `authoritySeq` / `frontierUrl`) means the global read-all write is still running
 * on the server and MUST NOT fall through to [WireReadReceipt] (whose `ok` defaults to `true`).
 */
fun parseInboxReadAllResult(
    bodyText: String,
    statusCode: Int = 200,
): ReadReceiptResult? {
    val pending = runCatching {
        unreadJson.decodeFromString(ReadMutationPendingResponseDto.serializer(), bodyText)
    }.getOrNull()
    if (statusCode == 202) {
        if (pending == null || pending.mutationId.isBlank()) return null
        return ReadReceiptResult(
            changed = true,
            pendingMutation =
                ReadMutationPendingReceipt(
                    mutationId = pending.mutationId,
                    authoritySeq = pending.authoritySeq,
                    frontierUrl = pending.frontierUrl,
                ),
        )
    }
    if (pending != null && pending.mutationId.isNotBlank() && pending.status == "admitted") {
        return ReadReceiptResult(
            changed = true,
            pendingMutation =
                ReadMutationPendingReceipt(
                    mutationId = pending.mutationId,
                    authoritySeq = pending.authoritySeq,
                    frontierUrl = pending.frontierUrl,
                ),
        )
    }
    return parseReadReceiptResult(bodyText)
}

@Serializable
private data class WireReadMutationFrontier(
    val lastTerminalAuthoritySeq: Long? = null,
    val items: List<WireReadMutationFrontierItem> = emptyList(),
)

@Serializable
private data class WireReadMutationFrontierItem(
    val mutationId: String? = null,
    val authoritySeq: Long? = null,
    val state: String? = null,
)

/**
 * Parses `GET /api/read-mutations/frontier?mutationId=<id>` (`#triage:#988`):
 * - `true` when `lastTerminalAuthoritySeq >= authoritySeq` or the matching item reached
 *   `"applied"` / `"retired_no_effect"`.
 * - `false` when the frontier decoded cleanly and the mutation is still `"admitted"` / `"executing"`.
 * - `null` on contract mismatch / invalid JSON.
 */
fun parseReadMutationFrontierTerminal(
    bodyText: String,
    mutationId: String,
    authoritySeq: Long,
): Boolean? = runCatching {
    val decoded = unreadJson.decodeFromString(WireReadMutationFrontier.serializer(), bodyText)
    val matchingItem = decoded.items.firstOrNull { it.mutationId == mutationId }
    if (decoded.lastTerminalAuthoritySeq == null && matchingItem == null) return@runCatching null
    val seqReached = decoded.lastTerminalAuthoritySeq != null && decoded.lastTerminalAuthoritySeq >= authoritySeq
    val itemTerminal = matchingItem?.state == "applied" || matchingItem?.state == "retired_no_effect"
    seqReached || itemTerminal
}.getOrNull()
