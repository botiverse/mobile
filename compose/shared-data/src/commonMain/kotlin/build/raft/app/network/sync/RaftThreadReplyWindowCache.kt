package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One stored reply summary row of [RaftThreadReplyWindowStorage]: the window is the encoded model. */
@RaftCoreInternalApi data class RaftStoredThreadReplyWindowRow(
    val parentMessageId: String,
    val threadChannelId: String,
    val replyCount: Int,
    val windowJson: String,
)

/**
 * Durable backing of [RaftThreadReplyWindowCache]: one row per thread parent message, keyed by its
 * replies page ([ThreadRepliesPageIdentity]) and parent message id (`threadReplySummaryEntity`).
 */
@RaftCoreInternalApi interface RaftThreadReplyWindowStorage {
    /** The stored rows of [parentMessageIds] in [page] (absent parents are left out). */
    suspend fun readParents(
        page: ThreadRepliesPageIdentity,
        parentMessageIds: Collection<String>,
    ): List<RaftStoredThreadReplyWindowRow>

    /** The [limit] most recently written rows of [page]. */
    suspend fun readRecent(page: ThreadRepliesPageIdentity, limit: Int): List<RaftStoredThreadReplyWindowRow>

    /**
     * Writes [upserts] and deletes [deletes] of [page] in one transaction, then keeps only the
     * [maxParentsPerPage] most recently written rows of the page. With [replaceExisting] false an
     * upsert never replaces a row the page already holds (legacy import).
     */
    suspend fun write(
        page: ThreadRepliesPageIdentity,
        upserts: List<RaftStoredThreadReplyWindowRow>,
        deletes: Collection<String>,
        maxParentsPerPage: Int,
        replaceExisting: Boolean = true,
    )

    suspend fun clearAll()

    /** Drops [serverId]'s rows ([principalId] null = of every principal). */
    suspend fun dropServer(serverId: String, principalId: String?)

    /**
     * Reads and removes the schema v12 per-page JSON snapshots (page key to value); empty once
     * they were imported.
     */
    suspend fun takeLegacyPages(): Map<String, String> = emptyMap()
}

/** One cached latest-replies window of a parent message. */
@RaftCoreInternalApi data class RaftCachedThreadReplyWindow(
    val threadChannelId: String,
    val model: ThreadRepliesReadModel,
)

/** The schema v12 snapshot format (one JSON value per replies page), read only to import it. */
@Serializable
private data class RaftLegacyThreadReplyWindowPage(
    val parents: List<RaftLegacyThreadReplyWindow> = emptyList(),
)

@Serializable
private data class RaftLegacyThreadReplyWindow(
    val parentMessageId: String,
    val threadChannelId: String,
    val model: ThreadRepliesReadModel,
)

/**
 * The reply summaries of thread parent messages (the replies block under a message: reply count +
 * the latest reply previews with their senders), stored per parent beside the stored messages and
 * kept current from every source: authoritative summaries ([record]) and realtime replies and edits
 * ([foldLiveReply], [applyReplyUpdate]).
 *
 * A row of the durable message store carries only its reply count; the inline previews are this
 * store's. A page read from disk (first frame, older or newer page) takes its parents' summaries from
 * here ([load], [loadParents]), so it renders the same complete rows as a network page without a
 * request (dm:@artin:#208, #209). Until schema v13 the windows were one JSON value per conversation
 * capped at its 64 most recently written parents, and only the first frame read them: older parents
 * paged from disk showed only "N replies".
 *
 * Memory holds the parents read or written in this process; disk is the source of truth. Writes are
 * write-behind on [scope]: a write lands in memory at once, the row on disk right after. A live fold
 * or edit for a parent not read yet is queued and applied onto the disk row when it is read.
 * The principal is part of the page, so on sign-out only the memory is dropped ([clearMemory]) and
 * the same account reads its rows again (owner decision 2026-10-27, see AccountLocalData).
 */
@RaftCoreInternalApi class RaftThreadReplyWindowCache(
    private val storage: RaftThreadReplyWindowStorage,
    private val scope: CoroutineScope,
    private val maxParentsPerPage: Int = DefaultMaxParentsPerPage,
    /**
     * Rows a page's first load reads by recency. The parents on screen are read by id
     * ([ensureParentsLoadedLocked]), so this only warms memory and stays small: decoding up to
     * [maxParentsPerPage] JSON windows on every conversation open would grow with the table.
     */
    private val recentReadLimit: Int = DefaultRecentReadLimit,
    private val diagnosticsLogger: (String) -> Unit = {},
) {
    /** A live change for a parent whose stored row was not read yet; applied in arrival order. */
    private class PendingChange(
        val transform: (RaftCachedThreadReplyWindow?) -> RaftCachedThreadReplyWindow?,
    )

    private class PageMemory(val page: ThreadRepliesPageIdentity) {
        /** Parents whose stored state is known; null = known to have no row. Insertion order = recency. */
        val windows = LinkedHashMap<String, RaftCachedThreadReplyWindow?>()
        val dirty = mutableSetOf<String>()
        val pending = mutableMapOf<String, MutableList<PendingChange>>()
        var recentLoaded = false
    }

    private val lock = SynchronizedObject()
    private val pages = mutableMapOf<String, PageMemory>()
    private val ioMutex = Mutex()
    private var clearGeneration = 0L
    private var diskWipePending = false
    private var legacyImported = false

    /** Zero-I/O snapshot of the windows of [page] already in memory, with queued live changes applied. */
    fun peekLoaded(page: ThreadRepliesPageIdentity): Map<String, RaftCachedThreadReplyWindow> {
        if (!page.isValid()) return emptyMap()
        return synchronized(lock) {
            val memory = pages[page.key] ?: return@synchronized emptyMap()
            val merged = LinkedHashMap<String, RaftCachedThreadReplyWindow>()
            memory.windows.forEach { (parentMessageId, window) -> if (window != null) merged[parentMessageId] = window }
            memory.pending.forEach { (parentMessageId, changes) ->
                var window: RaftCachedThreadReplyWindow? = merged[parentMessageId]
                changes.forEach { change -> window = change.transform(window) }
                val result = window
                if (result != null) merged[parentMessageId] = result else merged.remove(parentMessageId)
            }
            merged
        }
    }

    /**
     * The windows of [page] for a screen's first frame: the most recently written ones plus those of
     * [parentMessageIds] (the parents the frame shows), keyed by parent message id.
     */
    suspend fun load(
        page: ThreadRepliesPageIdentity,
        parentMessageIds: Collection<String> = emptyList(),
    ): Map<String, RaftCachedThreadReplyWindow> {
        if (!page.isValid()) return emptyMap()
        val parents = parentMessageIds.filter { it.isNotBlank() }.toSet()
        ioMutex.withLock {
            ensureRecentLoadedLocked(page)
            ensureParentsLoadedLocked(page, parents)
            settleLocked(page.key)
        }
        return synchronized(lock) {
            pages[page.key]?.windows.orEmpty().mapNotNull { (parentMessageId, window) ->
                window?.let { parentMessageId to it }
            }.toMap()
        }
    }

    /** The stored windows of [parentMessageIds] in [page] (parents without one are left out). */
    suspend fun loadParents(
        page: ThreadRepliesPageIdentity,
        parentMessageIds: Collection<String>,
    ): Map<String, RaftCachedThreadReplyWindow> {
        if (!page.isValid()) return emptyMap()
        val parents = parentMessageIds.filter { it.isNotBlank() }.toSet()
        if (parents.isEmpty()) return emptyMap()
        ioMutex.withLock {
            ensureParentsLoadedLocked(page, parents)
            settleLocked(page.key)
        }
        return synchronized(lock) {
            val windows = pages[page.key]?.windows ?: return@synchronized emptyMap()
            parents.mapNotNull { parentMessageId -> windows[parentMessageId]?.let { parentMessageId to it } }.toMap()
        }
    }

    /**
     * Monotonically folds a live reply frame (from off-page `thread:updated` or viewer send) onto
     * whatever window already exists on disk or in memory for [identity], without ever clobbering
     * an existing multi-reply window with a lone frame. Works for first replies and unread rows.
     */
    fun foldLiveReply(
        identity: ThreadRepliesScopeIdentity,
        reply: ReplyPreview,
        replyCount: Int,
    ) {
        if (!identity.isValid()) return
        if (reply.messageId.isBlank()) return
        change(identity) { existing ->
            val baseline =
                existing
                    ?.takeIf { it.threadChannelId == identity.threadChannelId }
                    ?.model
                    ?: initialThreadRepliesReadModel(emptyList(), 0, InlineThreadReplyPreviewLimit)
            val mergedCount = maxOf(replyCount.coerceAtLeast(0), baseline.replyCount)
            val nextModel = baseline.applyReplyFrame(reply, mergedCount, InlineThreadReplyPreviewLimit)
            if (nextModel.replies.isEmpty()) existing else RaftCachedThreadReplyWindow(identity.threadChannelId, nextModel)
        }
    }

    /**
     * An edited reply (`thread:reply_updated`): rewrites it in the stored window of its parent when the
     * window holds it, as the open page's replies host does; nothing changes otherwise.
     */
    fun applyReplyUpdate(
        identity: ThreadRepliesScopeIdentity,
        messageId: String,
        seq: Long,
        content: String,
        updatedAt: String,
        attachmentCount: Int?,
    ) {
        if (!identity.isValid() || messageId.isBlank()) return
        change(identity) { existing ->
            val window = existing?.takeIf { it.threadChannelId == identity.threadChannelId } ?: return@change existing
            val updated = window.model.applyReplyUpdate(messageId, seq, content, updatedAt, attachmentCount)
            if (updated === window.model) existing else window.copy(model = updated)
        }
    }

    private fun change(
        identity: ThreadRepliesScopeIdentity,
        transform: (RaftCachedThreadReplyWindow?) -> RaftCachedThreadReplyWindow?,
    ) {
        val pageKey = identity.page.key
        val parentMessageId = identity.parentMessageId
        val shouldFlush =
            synchronized(lock) {
                val memory = pages.getOrPut(pageKey) { PageMemory(identity.page) }
                if (parentMessageId in memory.windows && parentMessageId !in memory.pending) {
                    val existing = memory.windows[parentMessageId]
                    val next = transform(existing)
                    if (next == existing) return@synchronized false
                    memory.put(parentMessageId, next)
                } else {
                    memory.pending.getOrPut(parentMessageId) { mutableListOf() }
                        .add(PendingChange(transform))
                }
                true
            }
        if (shouldFlush) {
            scope.launch { flush(identity.page) }
        }
    }

    /**
     * Records accepted windows (authoritative summaries and realtime frames). A window with no
     * conversation replies left is removed instead of being stored.
     */
    fun record(projections: Collection<ThreadRepliesAcceptedProjection>) {
        if (projections.isEmpty()) return
        val changedPages = mutableMapOf<String, ThreadRepliesPageIdentity>()
        synchronized(lock) {
            projections.forEach { projection ->
                val identity = projection.identity
                if (!identity.isValid()) return@forEach
                val memory = pages.getOrPut(identity.page.key) { PageMemory(identity.page) }
                val next =
                    RaftCachedThreadReplyWindow(identity.threadChannelId, projection.model)
                        .takeIf { projection.model.replies.isNotEmpty() }
                val current = memory.windows[identity.parentMessageId]
                // A message without replies that holds no window here has nothing to remove.
                if (current == next) return@forEach
                // Live changes still queued for this parent apply on top of it when it settles.
                memory.put(identity.parentMessageId, next)
                changedPages[identity.page.key] = identity.page
            }
        }
        changedPages.values.forEach { page -> scope.launch { flush(page) } }
    }

    /**
     * Drops every stored window (auth session ended). Memory is cleared synchronously, so it can
     * run inside the auth terminal-revision gate; pending write-behind flushes of the old
     * generation are discarded, and the disk wipe is queued behind any flush already writing.
     */
    fun clearAll() {
        synchronized(lock) {
            clearGeneration += 1
            pages.clear()
            diskWipePending = true
        }
        scope.launch { ioMutex.withLock { wipeDiskIfPendingLocked() } }
    }

    /**
     * Sign-out: drops the in-memory windows (and the old session's pending write-behind flushes) but keeps
     * the disk rows; their pages carry the principal, so only the same account reads them again.
     */
    fun clearMemory() {
        synchronized(lock) {
            clearGeneration += 1
            pages.clear()
        }
    }

    /**
     * Lost access to [serverId]: drops that server's windows ([principalId] null = of every principal) from
     * memory and disk; the other servers' windows stay.
     */
    suspend fun dropServer(serverId: String, principalId: String? = null) {
        val server = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val principal = principalId?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            pages.entries.removeAll { (_, memory) ->
                memory.page.serverId == server && (principal == null || memory.page.principalId == principal)
            }
        }
        ioMutex.withLock {
            wipeDiskIfPendingLocked()
            importLegacyIfNeededLocked()
            runCatchingStorage("drop_server") { storage.dropServer(server, principal) }
        }
    }

    private suspend fun flush(page: ThreadRepliesPageIdentity) {
        ioMutex.withLock { settleLocked(page.key) }
    }

    /** Must run under [ioMutex]: every disk read or write first completes a pending wipe and the legacy import. */
    private suspend fun prepareDiskLocked() {
        wipeDiskIfPendingLocked()
        importLegacyIfNeededLocked()
    }

    private suspend fun wipeDiskIfPendingLocked() {
        val pending = synchronized(lock) { diskWipePending.also { diskWipePending = false } }
        if (pending) runCatchingStorage("clear") { storage.clearAll() }
    }

    /** Must run under [ioMutex]. Reads the recent rows of [page] once per process (memory wins). */
    private suspend fun ensureRecentLoadedLocked(page: ThreadRepliesPageIdentity) {
        prepareDiskLocked()
        val generation =
            synchronized(lock) {
                if (pages[page.key]?.recentLoaded == true) return
                clearGeneration
            }
        val rows = runCatchingStorage("read_recent") { storage.readRecent(page, recentReadLimit.coerceAtMost(maxParentsPerPage)) } ?: return
        synchronized(lock) {
            if (generation != clearGeneration) return
            val memory = pages.getOrPut(page.key) { PageMemory(page) }
            // Oldest first, so the most recently written end up last (most recent) in memory.
            rows.asReversed().forEach { row -> memory.adoptDiskRow(row.parentMessageId, row.decode()) }
            memory.recentLoaded = true
        }
    }

    /** Must run under [ioMutex]. Reads the rows of the [parentMessageIds] memory does not know yet. */
    private suspend fun ensureParentsLoadedLocked(page: ThreadRepliesPageIdentity, parentMessageIds: Set<String>) {
        prepareDiskLocked()
        val (generation, missing) =
            synchronized(lock) {
                val known = pages[page.key]?.windows
                clearGeneration to parentMessageIds.filter { known == null || it !in known }
            }
        if (missing.isEmpty()) return
        val rows =
            missing.chunked(ReadChunkSize).flatMap { chunk ->
                runCatchingStorage("read_parents") { storage.readParents(page, chunk) } ?: return
            }
        val byParent = rows.associateBy { it.parentMessageId }
        synchronized(lock) {
            if (generation != clearGeneration) return
            val memory = pages.getOrPut(page.key) { PageMemory(page) }
            missing.forEach { parentMessageId ->
                memory.adoptDiskRow(parentMessageId, byParent[parentMessageId]?.decode())
            }
        }
    }

    /**
     * Must run under [ioMutex]. Reads the rows queued live changes need, applies the changes and
     * writes every changed row of the page.
     */
    private suspend fun settleLocked(pageKey: String) {
        val page = synchronized(lock) { pages[pageKey]?.page } ?: return
        val needed = synchronized(lock) { pages[pageKey]?.pending?.keys?.toSet().orEmpty() }
        if (needed.isNotEmpty()) ensureParentsLoadedLocked(page, needed)
        prepareDiskLocked()
        val (generation, upserts, deletes) =
            synchronized(lock) {
                val memory = pages[pageKey] ?: return
                memory.pending.toList().forEach { (parentMessageId, changes) ->
                    if (parentMessageId !in memory.windows) return@forEach
                    var window = memory.windows[parentMessageId]
                    changes.forEach { change -> window = change.transform(window) }
                    memory.pending.remove(parentMessageId)
                    if (window != memory.windows[parentMessageId]) memory.put(parentMessageId, window)
                }
                val upserts = mutableListOf<RaftStoredThreadReplyWindowRow>()
                val deletes = mutableListOf<String>()
                memory.dirty.forEach { parentMessageId ->
                    val window = memory.windows[parentMessageId]
                    if (window == null) {
                        deletes += parentMessageId
                    } else {
                        upserts += window.encode(parentMessageId)
                    }
                }
                memory.dirty.clear()
                memory.trim(maxParentsPerPage)
                Triple(clearGeneration, upserts, deletes)
            }
        if (upserts.isEmpty() && deletes.isEmpty()) return
        if (synchronized(lock) { generation != clearGeneration }) return
        runCatchingStorage("write") { storage.write(page, upserts, deletes, maxParentsPerPage) }
    }

    /** Must run under [ioMutex]. Moves the schema v12 per-page JSON snapshots into rows, once. */
    private suspend fun importLegacyIfNeededLocked() {
        if (legacyImported) return
        legacyImported = true
        val legacy = runCatchingStorage("legacy_read") { storage.takeLegacyPages() }.orEmpty()
        var imported = 0
        legacy.forEach { (pageKey, value) ->
            val page = legacyPageIdentity(pageKey) ?: return@forEach
            val stored =
                runCatching { StorageJson.decodeFromString(RaftLegacyThreadReplyWindowPage.serializer(), value) }
                    .getOrNull()
                    ?: return@forEach
            val rows =
                stored.parents
                    .filter { it.parentMessageId.isNotBlank() && it.threadChannelId.isNotBlank() && it.model.replies.isNotEmpty() }
                    .map { RaftCachedThreadReplyWindow(it.threadChannelId, it.model).encode(it.parentMessageId) }
            if (rows.isEmpty()) return@forEach
            runCatchingStorage("legacy_import") {
                storage.write(page, rows, emptyList(), maxParentsPerPage, replaceExisting = false)
            }
            imported += rows.size
        }
        if (legacy.isNotEmpty()) {
            diagnosticsLogger("thread_reply_window_cache operation=legacy_import pages=${legacy.size} rows=$imported")
        }
    }

    private fun PageMemory.put(parentMessageId: String, window: RaftCachedThreadReplyWindow?) {
        // Re-insert so the most recently written parents are the last to be trimmed from memory.
        windows.remove(parentMessageId)
        windows[parentMessageId] = window
        dirty += parentMessageId
    }

    /** A row read from disk; never replaces what memory already holds (memory is newer). */
    private fun PageMemory.adoptDiskRow(parentMessageId: String, window: RaftCachedThreadReplyWindow?) {
        if (parentMessageId in windows) return
        windows[parentMessageId] = window
    }

    /** Keeps memory bounded: drops the least recently written parents that have nothing left to write. */
    private fun PageMemory.trim(limit: Int) {
        if (windows.size <= limit) return
        val iterator = windows.keys.iterator()
        var excess = windows.size - limit
        while (excess > 0 && iterator.hasNext()) {
            val parentMessageId = iterator.next()
            if (parentMessageId in dirty || parentMessageId in pending) continue
            iterator.remove()
            excess -= 1
        }
        recentLoaded = false
    }

    private fun RaftCachedThreadReplyWindow.encode(parentMessageId: String): RaftStoredThreadReplyWindowRow =
        RaftStoredThreadReplyWindowRow(
            parentMessageId = parentMessageId,
            threadChannelId = threadChannelId,
            replyCount = model.replyCount,
            windowJson = StorageJson.encodeToString(ThreadRepliesReadModel.serializer(), model),
        )

    private fun RaftStoredThreadReplyWindowRow.decode(): RaftCachedThreadReplyWindow? {
        if (parentMessageId.isBlank() || threadChannelId.isBlank()) return null
        val model =
            runCatching { StorageJson.decodeFromString(ThreadRepliesReadModel.serializer(), windowJson) }.getOrNull()
                ?: return null
        if (model.replies.isEmpty()) return null
        return RaftCachedThreadReplyWindow(threadChannelId, model)
    }

    private suspend fun <T> runCatchingStorage(operation: String, block: suspend () -> T): T? =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            diagnosticsLogger(
                "thread_reply_window_cache operation=$operation result=failure " +
                    "type=${failure::class.simpleName.orEmpty()}"
            )
            null
        }

    @RaftCoreInternalApi companion object {
        /**
         * Rows kept per conversation: as many as the durable message store keeps facts per scope
         * (`CanonicalMessageV2RetentionPolicy.maxFactsPerScope`), so every stored parent can keep its summary.
         */
        const val DefaultMaxParentsPerPage = 500

        /** Rows read by recency when a page first loads (the v12 snapshot's cap); see [recentReadLimit]. */
        const val DefaultRecentReadLimit = 64

        /** [ThreadRepliesPageIdentity.key]'s separator. */
        const val PageKeySeparator = "\u001f"

        /** Parent ids per `IN (...)` read, well below SQLite's bound-parameter limit. */
        private const val ReadChunkSize = 200
        private val StorageJson = Json { ignoreUnknownKeys = true }

        private fun legacyPageIdentity(pageKey: String): ThreadRepliesPageIdentity? {
            val parts = pageKey.split(PageKeySeparator)
            if (parts.size != 4) return null
            return ThreadRepliesPageIdentity(parts[0], parts[1], parts[2], parts[3]).takeIf { it.isValid() }
        }
    }
}
