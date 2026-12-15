package build.raft.app.data.realtime

import build.raft.app.model.Message
import build.raft.app.model.SyncResumeResponse
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * One held message candidate for `sync:resume` `refreshIds` (`#wg-mobile-sync:#536`,
 * `botiverse/slock` `#19142` / `#19146`, `#triage:#853`).
 */
data class SyncResumeHeldMessage(
    val id: String,
    val seq: Long = 0L,
    val isLocalOnly: Boolean = false,
)

/**
 * One loaded/open conversation whose held messages may be probed by `sync:resume` `refreshIds`.
 */
data class SyncResumeHeldConversation(
    val conversationId: String,
    val messages: List<SyncResumeHeldMessage>,
    val visible: Boolean,
)

/** Result of selecting held server message IDs for a round's first `sync:resume`. */
data class SyncResumeRefreshAsk(
    /** Distinct server UUIDs to send in `refreshIds`, in priority order (visible first, newest first). */
    val ids: List<String>,
    /** Conversations whose every eligible held server message ID fit within the cap. */
    val covered: Set<String>,
)

/** Settlement decision for one `sync:resume:response` against the round's pending refresh ask. */
data class SyncResumeRefreshOutcome(
    /** Rows to apply in place as `message:updated`. */
    val updated: List<Message>,
    /**
     * Conversations whose held rows are known current (lift their connect gap mark when the resume
     * was otherwise complete); null means settle as before this arm (older server or no ask sent).
     */
    val covered: Set<String>?,
    /** Visible/open conversations whose held rows should be refreshed in place from their latest page. */
    val rereadConversationIds: Set<String>,
)

/**
 * Bridge installed by `RaftSharedStoreProvider` connecting the realtime layer (`SocketIoRealtimeClient`
 * / `RaftIosRealtimeHost` / `SharedRealtimeDomainEventOwner`) with feature flags and thread stores.
 */
interface SyncResumeRefreshHost {
    /** True only when `mobile_sync_resume_refresh_v0` is enabled for [serverId]. */
    fun isEnabled(serverId: String): Boolean

    /** Loaded/open conversations for [serverId] (visible and cached) with their currently held messages. */
    fun snapshotHeldConversations(serverId: String): List<SyncResumeHeldConversation>

    /** Conversation IDs currently visible/open on screen for [serverId]. */
    fun visibleConversationIds(serverId: String): Set<String>

    /** Marks loaded non-visible cached conversations for [serverId] with a connect in-place gap mark. */
    fun holdLoadedConversationsForConnect(serverId: String, visibleConversationIds: Set<String>)

    /**
     * Settles connect in-place gap marks for [serverId] after `sync:resume:response`:
     * when [complete] is true, lifts marks on held conversations in [coveredConversationIds]
     * (or all held conversations when [coveredConversationIds] is null); when [complete] is false,
     * leaves all held marks in place so opening those conversations re-reads from network.
     */
    fun settleLoadedConversationsAfterResume(
        serverId: String,
        complete: Boolean,
        coveredConversationIds: Set<String>?,
    )

    /** Patches cached non-visible conversation payloads for [serverId] in place with [updated] rows. */
    fun applyUpdatedRowsToCachedConversations(serverId: String, updated: List<Message>)

    /** Clears pending connect in-place gap marks for [serverId] (server reset / switch). */
    fun clearConnectInPlaceGapsForServer(serverId: String) = Unit

    /** Clears all pending connect in-place gap marks across all servers (sign-out / account switch). */
    fun clearAllConnectInPlaceGaps() = Unit
}

private val SyncResumeRefreshUuidRegex =
    Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/** True iff [id] is a canonical UUID accepted by slock `parseSyncHeldIds` (`sync:resume` `refreshIds`). */
fun isValidSyncResumeRefreshId(id: String): Boolean = SyncResumeRefreshUuidRegex.matches(id)

/**
 * Selects up to [cap] distinct server message UUIDs for `sync:resume` `refreshIds`
 * (mirrors `botiverse/slock` `packages/web/src/store/syncResumeRefresh.ts::refreshAskFor`):
 *
 * 1. Visible/open conversations with non-empty held messages first (in visible order).
 * 2. Other cached/open conversations with non-empty held messages next, ordered by their newest
 *    server `seq` descending.
 * 3. Within each conversation, eligible server messages (non-local-only, valid UUID) sorted newest
 *    first (`seq` descending), deduplicated across conversations.
 * 4. A conversation is added to [SyncResumeRefreshAsk.covered] only if all of its eligible held
 *    server message IDs fit within [cap].
 */
fun computeSyncResumeRefreshAsk(
    conversations: List<SyncResumeHeldConversation>,
    cap: Int = RealtimeSyncHorizon.RefreshIdsCap,
): SyncResumeRefreshAsk {
    if (cap <= 0 || conversations.isEmpty()) {
        return SyncResumeRefreshAsk(ids = emptyList(), covered = emptySet())
    }
    val dedupedById = LinkedHashMap<String, SyncResumeHeldConversation>(conversations.size)
    for (conversation in conversations) {
        val cleanId = conversation.conversationId.trim()
        if (cleanId.isEmpty() || conversation.messages.isEmpty()) continue
        val existing = dedupedById[cleanId]
        if (existing == null || (!existing.visible && conversation.visible)) {
            dedupedById[cleanId] = conversation.copy(conversationId = cleanId)
        }
    }
    if (dedupedById.isEmpty()) {
        return SyncResumeRefreshAsk(ids = emptyList(), covered = emptySet())
    }
    val visible = ArrayList<SyncResumeHeldConversation>()
    val others = ArrayList<SyncResumeHeldConversation>()
    for (conversation in dedupedById.values) {
        if (conversation.visible) visible += conversation else others += conversation
    }
    others.sortByDescending { conversation ->
        var maxSeq = 0L
        for (message in conversation.messages) {
            if (!message.isLocalOnly && message.seq > maxSeq) maxSeq = message.seq
        }
        maxSeq
    }
    val ids = ArrayList<String>(minOf(cap, 64))
    val seen = HashSet<String>()
    val covered = LinkedHashSet<String>()
    for (conversation in visible + others) {
        if (ids.size >= cap) break
        val eligible =
            conversation.messages
                .asSequence()
                .filter { !it.isLocalOnly && isValidSyncResumeRefreshId(it.id) }
                .sortedByDescending { it.seq }
                .toList()
        var complete = true
        for (message in eligible) {
            if (message.id in seen) continue
            if (ids.size >= cap) {
                complete = false
                break
            }
            seen += message.id
            ids += message.id
        }
        if (complete) covered += conversation.conversationId
    }
    return SyncResumeRefreshAsk(ids = ids, covered = covered)
}

/**
 * Per-server state machine for the `sync:resume` held-message refresh arm (`#wg-mobile-sync:#536`,
 * `slock#19142` / `#19146`). Strictly gated behind `mobile_sync_resume_refresh_v0` (default OFF):
 * when the flag is OFF (or no host is installed), every entry point is a safe no-op and returns
 * zero `refreshIds` / zero reread targets.
 */
class SyncResumeRefreshCoordinator(
    host: SyncResumeRefreshHost? = null,
    private val cap: Int = RealtimeSyncHorizon.RefreshIdsCap,
) {
    private data class PendingAsk(
        /** Non-null when `sync:resume` carried a `sinceHorizon`; null when it had no horizon. */
        val ask: SyncResumeRefreshAsk?,
        /** Visible conversations with held rows when a first no-horizon resume went out. */
        val noHorizonRereadIds: Set<String>,
    )

    private val lock = SynchronizedObject()
    private var currentHost: SyncResumeRefreshHost? = host
    private val pendingByServer = HashMap<String, PendingAsk>()
    /** Memoizes the settled response for the same incoming event instance across process + shell owners. */
    private val lastSettledByServer = HashMap<String, Pair<SyncResumeResponse, SyncResumeResponse>>()
    /** Servers whose first no-horizon refresh already ran in the current sync start. */
    private val noHorizonRefreshedServers = HashSet<String>()

    fun installHost(host: SyncResumeRefreshHost?) {
        synchronized(lock) {
            currentHost = host
            pendingByServer.clear()
            lastSettledByServer.clear()
            noHorizonRefreshedServers.clear()
        }
    }

    fun isEnabled(serverId: String): Boolean {
        val clean = serverId.trim()
        if (clean.isEmpty()) return false
        val host = synchronized(lock) { currentHost } ?: return false
        return runCatching { host.isEnabled(clean) }.getOrDefault(false)
    }

    /** Called on socket connect/reconnect before `sync:resume` runs. No-op when the flag is OFF. */
    fun onSocketConnected(serverId: String) {
        val clean = serverId.trim()
        if (clean.isEmpty()) return
        val host = synchronized(lock) { currentHost } ?: return
        if (!runCatching { host.isEnabled(clean) }.getOrDefault(false)) return
        val visible = runCatching { host.visibleConversationIds(clean) }.getOrDefault(emptySet())
        runCatching { host.holdLoadedConversationsForConnect(clean, visible) }
    }

    /**
     * Records the refresh ask for an outgoing `sync:resume` and returns the `refreshIds` to attach
     * (always empty when the flag is OFF or [withHorizon] is false).
     */
    fun prepareResume(serverId: String, withHorizon: Boolean): List<String> {
        val clean = serverId.trim()
        if (clean.isEmpty()) return emptyList()
        val host = synchronized(lock) { currentHost }
        if (host == null || !runCatching { host.isEnabled(clean) }.getOrDefault(false)) {
            synchronized(lock) {
                pendingByServer.remove(clean)
                lastSettledByServer.remove(clean)
            }
            return emptyList()
        }
        val conversations = runCatching { host.snapshotHeldConversations(clean) }.getOrDefault(emptyList())
        if (!withHorizon) {
            synchronized(lock) {
                val ids =
                    if (clean in noHorizonRefreshedServers) {
                        emptySet()
                    } else {
                        conversations
                            .asSequence()
                            .filter { it.visible && it.messages.isNotEmpty() }
                            .map { it.conversationId.trim() }
                            .filter { it.isNotEmpty() }
                            .toSet()
                    }
                lastSettledByServer.remove(clean)
                pendingByServer[clean] = PendingAsk(ask = null, noHorizonRereadIds = ids)
            }
            return emptyList()
        }
        val ask = computeSyncResumeRefreshAsk(conversations, cap = cap)
        synchronized(lock) {
            lastSettledByServer.remove(clean)
            pendingByServer[clean] = PendingAsk(ask = ask, noHorizonRereadIds = emptySet())
        }
        return ask.ids
    }

    /**
     * Settles one `sync:resume:response` against the round's pending refresh ask:
     * 1. Computes [SyncResumeRefreshOutcome].
     * 2. Patches cached non-visible conversations in place with `updated` rows.
     * 3. Lifts connect in-place gap marks only on vouched conversations (or none on `refreshUnavailable` / incomplete).
     * 4. Returns a copy of [response] carrying [SyncResumeResponse.refreshHeldRowsConversationIds]
     *    for visible/open conversations that need an in-place latest-page refresh.
     *
     * When the flag is OFF, clears any stale pending ask and returns [response] untouched (zero reads).
     */
    fun settleResumeResponse(serverId: String, response: SyncResumeResponse): SyncResumeResponse {
        val clean = serverId.trim()
        if (clean.isEmpty()) return response
        val (host, sent, cachedSettled) =
            synchronized(lock) {
                val memo = lastSettledByServer[clean]
                if (memo != null && (memo.first === response || memo.second === response)) {
                    Triple(currentHost, null, memo.second)
                } else {
                    Triple(currentHost, pendingByServer.remove(clean), null)
                }
            }
        if (cachedSettled != null) return cachedSettled
        if (host == null || !runCatching { host.isEnabled(clean) }.getOrDefault(false)) {
            return response
        }
        val outcome = computeOutcome(clean, sent, response, host)
        if (outcome.updated.isNotEmpty()) {
            runCatching { host.applyUpdatedRowsToCachedConversations(clean, outcome.updated) }
        }
        val complete = !(response.hasMore || response.horizonReset || response.refreshUnavailable)
        runCatching {
            host.settleLoadedConversationsAfterResume(
                serverId = clean,
                complete = complete,
                coveredConversationIds = outcome.covered,
            )
        }
        val settled =
            response.copy(
                updated = if (response.refreshUnavailable) null else response.updated,
                refreshHeldRowsConversationIds = outcome.rereadConversationIds,
            )
        synchronized(lock) {
            lastSettledByServer[clean] = response to settled
        }
        return settled
    }

    private fun computeOutcome(
        serverId: String,
        sent: PendingAsk?,
        response: SyncResumeResponse,
        host: SyncResumeRefreshHost,
    ): SyncResumeRefreshOutcome {
        val updatedRows = if (response.refreshUnavailable) emptyList() else response.updated.orEmpty()
        if (sent == null) {
            return SyncResumeRefreshOutcome(
                updated = updatedRows,
                covered = null,
                rereadConversationIds = emptySet(),
            )
        }
        val ask = sent.ask
        if (ask == null) {
            if (sent.noHorizonRereadIds.isNotEmpty()) {
                synchronized(lock) { noHorizonRefreshedServers += serverId }
            }
            return SyncResumeRefreshOutcome(
                updated = updatedRows,
                covered = null,
                rereadConversationIds = sent.noHorizonRereadIds,
            )
        }
        val onScreen =
            runCatching { host.visibleConversationIds(serverId) }
                .getOrDefault(emptySet())
                .map(String::trim)
                .filter(String::isNotEmpty)
                .toSet()
        if (response.refreshUnavailable) {
            return SyncResumeRefreshOutcome(
                updated = emptyList(),
                covered = emptySet(),
                rereadConversationIds = onScreen,
            )
        }
        if (response.updated == null) {
            // Older server answering neither `updated` nor `refreshUnavailable`: settle as before.
            return SyncResumeRefreshOutcome(
                updated = emptyList(),
                covered = null,
                rereadConversationIds = emptySet(),
            )
        }
        return SyncResumeRefreshOutcome(
            updated = response.updated,
            covered = ask.covered,
            rereadConversationIds = onScreen.filterNot { it in ask.covered }.toSet(),
        )
    }

    /**
     * Forgets an unanswered pending ask on socket disconnect without resetting the server's
     * once-per-sync-start no-horizon refresh latch.
     */
    fun clearPending(serverId: String) {
        val clean = serverId.trim()
        if (clean.isEmpty()) return
        synchronized(lock) {
            pendingByServer.remove(clean)
            lastSettledByServer.remove(clean)
        }
    }

    /** Full server reset (server switch, server access lost): forgets pending ask, no-horizon latch, and gap marks. */
    fun resetServer(serverId: String) {
        val clean = serverId.trim()
        if (clean.isEmpty()) return
        val host =
            synchronized(lock) {
                pendingByServer.remove(clean)
                lastSettledByServer.remove(clean)
                noHorizonRefreshedServers.remove(clean)
                currentHost
            }
        runCatching { host?.clearConnectInPlaceGapsForServer(clean) }
    }

    /** Full process reset (sign-out, account switch): forgets all servers' pending asks, latches, and gap marks. */
    fun resetAll() {
        val host =
            synchronized(lock) {
                pendingByServer.clear()
                lastSettledByServer.clear()
                noHorizonRefreshedServers.clear()
                currentHost
            }
        runCatching { host?.clearAllConnectInPlaceGaps() }
    }
}

/**
 * Minimal primitive-only socket host bridge exported to iOS (`RaftIosRealtimeHost.swift`) so the
 * ObjC/Swift framework surface stays tiny (no domain models pulled into `objc-entry-points.txt`).
 */
object RealtimeSyncResumeRefreshSocketBridge {
    @kotlin.concurrent.Volatile
    internal var onSocketConnectedHandler: (String) -> Unit = {}

    @kotlin.concurrent.Volatile
    internal var prepareResumeHandler: (String, Boolean) -> List<String> = { _, _ -> emptyList() }

    @kotlin.concurrent.Volatile
    internal var clearPendingHandler: (String) -> Unit = {}

    @kotlin.concurrent.Volatile
    internal var resetServerHandler: (String) -> Unit = {}

    @kotlin.concurrent.Volatile
    internal var resetAllHandler: () -> Unit = {}

    fun onSocketConnected(serverId: String) = onSocketConnectedHandler(serverId)

    fun prepareResume(serverId: String, withHorizon: Boolean): List<String> =
        prepareResumeHandler(serverId, withHorizon)

    fun clearPending(serverId: String) = clearPendingHandler(serverId)

    fun resetServer(serverId: String) = resetServerHandler(serverId)

    fun resetAll() = resetAllHandler()
}

/**
 * Process-wide `sync:resume` refresh coordinator shared by Android/Desktop (`SocketIoRealtimeClient`),
 * iOS (`RaftIosRealtimeHost.swift` via [RealtimeSyncResumeRefreshSocketBridge]), and
 * `SharedRealtimeDomainEventOwner`.
 */
object RealtimeSyncResumeRefresh {
    val coordinator: SyncResumeRefreshCoordinator = SyncResumeRefreshCoordinator()

    init {
        RealtimeSyncResumeRefreshSocketBridge.onSocketConnectedHandler = coordinator::onSocketConnected
        RealtimeSyncResumeRefreshSocketBridge.prepareResumeHandler = coordinator::prepareResume
        RealtimeSyncResumeRefreshSocketBridge.clearPendingHandler = coordinator::clearPending
        RealtimeSyncResumeRefreshSocketBridge.resetServerHandler = coordinator::resetServer
        RealtimeSyncResumeRefreshSocketBridge.resetAllHandler = coordinator::resetAll
    }

    fun installHost(host: SyncResumeRefreshHost?) = coordinator.installHost(host)

    fun isEnabled(serverId: String): Boolean = coordinator.isEnabled(serverId)

    fun onSocketConnected(serverId: String) = coordinator.onSocketConnected(serverId)

    fun prepareResume(serverId: String, withHorizon: Boolean): List<String> =
        coordinator.prepareResume(serverId, withHorizon)

    fun settleResumeResponse(serverId: String, response: SyncResumeResponse): SyncResumeResponse =
        coordinator.settleResumeResponse(serverId, response)

    fun clearPending(serverId: String) = coordinator.clearPending(serverId)

    fun resetServer(serverId: String) = coordinator.resetServer(serverId)

    fun resetAll() = coordinator.resetAll()
}
