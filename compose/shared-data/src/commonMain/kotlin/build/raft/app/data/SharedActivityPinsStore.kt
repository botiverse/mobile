package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.ServerId
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Re-reads asked for within this window coalesce into one read (web `ACTIVITY_PINS_REFETCH_DEBOUNCE_MS`). */
@RaftCoreInternalApi const val ACTIVITY_PINS_REFETCH_DEBOUNCE_MS: Long = 300L

@RaftCoreInternalApi enum class ActivityPinsStatus {
    Idle,
    Loading,
    Loaded,
    Failed,
}

@RaftCoreInternalApi enum class PinActivityOutcome {
    Pinned,
    Full,
    Failed,
}

@RaftCoreInternalApi data class SharedActivityPinsState(
    /** The server the pins belong to; null before the first read or after clear. */
    val serverId: String? = null,
    val status: ActivityPinsStatus = ActivityPinsStatus.Idle,
    val pins: List<ActivityPinRow> = emptyList(),
    /**
     * Keys pinned from an open thread/task whose row was not yet loaded in Activity. Treated as
     * pinned immediately so the menu flips to "Unpin from Activity" without waiting for the refetch.
     */
    val awaitedKeys: Set<String> = emptySet(),
) {
    val loading: Boolean get() = status == ActivityPinsStatus.Loading
    val loaded: Boolean get() = status == ActivityPinsStatus.Loaded

    fun isPinnedKey(key: String): Boolean = key in awaitedKeys || pins.any { it.key == key }

    fun isThreadPinned(threadChannelId: String): Boolean = isPinnedKey(threadPinKey(threadChannelId))
}

/**
 * Per-server collapsed preference for Activity's Pinned group (web `activityPinsCollapsed.ts`,
 * storage prefix `"raft.activity.pins.collapsed."`). Missing or unreadable storage reads as open.
 */
@RaftCoreInternalApi class ActivityPinsCollapsedRepository(
    private val store: SharedPreferenceStore,
) {
    fun read(serverId: String?): Boolean {
        val key = key(serverId) ?: return false
        return runCatching { store.getString(key) == "1" }.getOrDefault(false)
    }

    fun write(serverId: String?, collapsed: Boolean) {
        val key = key(serverId) ?: return
        runCatching { store.putString(key, if (collapsed) "1" else null) }
    }

    private fun key(serverId: String?): String? =
        serverId?.trim()?.takeIf { it.isNotEmpty() }?.let { "$KeyPrefix$it" }

    companion object {
        const val KeyPrefix: String = "raft.activity.pins.collapsed."
    }
}

/**
 * Activity's Pinned group store (KMP mirror of web `packages/web/src/store/activityPinsStore.ts`,
 * `#proj-chat:#78`, behind [ACTIVITY_PINS_FEATURE_FLAG_KEY]):
 *
 * - Reads `GET /api/activity/pins` only while `activity_pins_v0` is enabled for the server.
 * - Per-server serialized write queue (`inFlight`, `writeGeneration`, `pendingMoves`,
 *   `settledOrder`) ensures pin/unpin/reorder land in requested order and any read that overlaps a
 *   write is dropped and refetched once the write queue settles.
 * - 300ms debounced refetch on `activity_pins:updated` and realtime reconnect.
 * - Strict server-switch, flag-off, and sign-out isolation: resetting drops queued writes before
 *   they reach the network and cancels timers/reads cleanly.
 */
@RaftCoreInternalApi class SharedActivityPinsStore(
    private val repository: ActivityPinsRepository,
    private val scope: CoroutineScope,
    private val isFlagEnabled: (ServerId) -> Boolean = { true },
    private val isServerActive: (String) -> Boolean = { true },
    private val currentInboxItems: (serverId: String) -> List<InboxItem> = { emptyList() },
    private val onThreadAutoFollowed: ((serverId: String, threadChannelId: String) -> Unit)? = null,
    private val logger: (String) -> Unit = {},
    private val channelEntityStore: SharedChannelEntityStore? = null,
) {
    private class ServerWrites {
        var inFlight: Int = 0
        var writeGeneration: Long = 0L
        var queueTail: Job? = null
        var pendingMoves: Int = 0
        var settledOrder: List<String> = emptyList()
    }

    private val lock = SynchronizedObject()
    private val _state = MutableStateFlow(SharedActivityPinsState())
    val state: StateFlow<SharedActivityPinsState> = _state.asStateFlow()

    private var readGeneration: Long = 0L
    private var writesByServer = mutableMapOf<String, ServerWrites>()
    private var loadJob: Job? = null
    private var refetchJob: Job? = null
    private var channelEntityObserveJob: Job? = null

    init {
        ensureChannelEntityObserver()
    }

    private fun ensureChannelEntityObserver() {
        val sharedStore = channelEntityStore ?: return
        synchronized(lock) {
            if (channelEntityObserveJob?.isActive == true) return
            channelEntityObserveJob =
                scope.launch {
                    sharedStore.state.collect { entityState ->
                        applyCanonicalChannelEntities(entityState)
                    }
                }
        }
    }

    private fun applyCanonicalChannelEntities(entityState: ChannelEntityStoreState) {
        if (entityState.byChannel.isEmpty() && entityState.pendingPatches.isEmpty()) return
        synchronized(lock) {
            val now = _state.value
            val cleanServerId = now.serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return@synchronized
            if (now.pins.isEmpty()) return@synchronized
            val nextPins = now.pins.overlayCanonicalChannelEntities(cleanServerId, entityState)
            if (nextPins !== now.pins) {
                _state.value = now.copy(pins = nextPins)
            }
        }
    }

    private fun writesOfLocked(serverId: String): ServerWrites =
        writesByServer.getOrPut(serverId) { ServerWrites() }

    /** Ensures [serverId] is loaded (or already loading) while `activity_pins_v0` is enabled. */
    fun ensureLoaded(serverId: String): Job? {
        ensureChannelEntityObserver()
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        if (!isFlagEnabled(ServerId(cleanServerId))) {
            resetServer(cleanServerId)
            return null
        }
        val alreadyActive =
            synchronized(lock) {
                val current = _state.value
                current.serverId == cleanServerId &&
                    (current.status == ActivityPinsStatus.Loading || current.status == ActivityPinsStatus.Loaded)
            }
        if (alreadyActive) return null
        return load(cleanServerId)
    }

    /** Launches a read of `GET /api/activity/pins` for [serverId]. */
    fun load(
        serverId: String,
        priority: DataRequestPriority = DataRequestPriority.Foreground,
    ): Job? {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        if (!isFlagEnabled(ServerId(cleanServerId))) {
            resetServer(cleanServerId)
            return null
        }
        ensureChannelEntityObserver()
        return synchronized(lock) {
            refetchJob?.cancel()
            refetchJob = null
            loadJob?.cancel()
            scope.launch {
                loadNow(cleanServerId, priority)
            }.also { loadJob = it }
        }
    }

    /** Reads `GET /api/activity/pins` for [serverId] now; drops stale or write-overlapping answers. */
    suspend fun loadNow(
        serverId: String,
        priority: DataRequestPriority = DataRequestPriority.Foreground,
    ) {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        if (!isFlagEnabled(ServerId(cleanServerId))) {
            resetServer(cleanServerId)
            return
        }
        ensureChannelEntityObserver()
        val (requestGen, writesRef, writesBefore) =
            synchronized(lock) {
                val nextGen = ++readGeneration
                refetchJob?.cancel()
                refetchJob = null
                val writes = writesOfLocked(cleanServerId)
                val current = _state.value
                if (current.serverId != cleanServerId) {
                    _state.value =
                        SharedActivityPinsState(
                            serverId = cleanServerId,
                            status = ActivityPinsStatus.Loading,
                        )
                } else if (current.status != ActivityPinsStatus.Loaded) {
                    _state.value = current.copy(status = ActivityPinsStatus.Loading)
                }
                Triple(nextGen, writes, writes.writeGeneration)
            }
        val result =
            try {
                repository.listPins(ServerId(cleanServerId), priority)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                logger("activity_pins_load_failed serverId=$cleanServerId error=${throwable::class.simpleName ?: "Throwable"}")
                DataResult.Error(ScreenError(code = "network", retryable = true, traceId = null))
            }
        synchronized(lock) {
            val now = _state.value
            if (requestGen != readGeneration || now.serverId != cleanServerId) return
            if (!isFlagEnabled(ServerId(cleanServerId))) {
                clearLocked()
                return
            }
            if (writesByServer[cleanServerId] !== writesRef) return
            if (writesRef.inFlight > 0) return
            if (writesRef.writeGeneration != writesBefore) {
                requestRefetchLocked(cleanServerId)
                return
            }
            when (result) {
                is DataResult.Content -> {
                    val overlaid =
                        overlayWithInboxItems(result.data, currentInboxItems(cleanServerId))
                            .let { pins ->
                                val entityState = channelEntityStore?.state?.value
                                if (entityState != null) {
                                    pins.overlayCanonicalChannelEntities(cleanServerId, entityState)
                                } else {
                                    pins
                                }
                            }
                    _state.value =
                        SharedActivityPinsState(
                            serverId = cleanServerId,
                            status = ActivityPinsStatus.Loaded,
                            pins = overlaid,
                            awaitedKeys = emptySet(),
                        )
                }
                is DataResult.Empty -> {
                    _state.value =
                        SharedActivityPinsState(
                            serverId = cleanServerId,
                            status = ActivityPinsStatus.Loaded,
                            pins = emptyList(),
                            awaitedKeys = emptySet(),
                        )
                }
                is DataResult.Error,
                is DataResult.NoPermission -> {
                    if (now.status != ActivityPinsStatus.Loaded) {
                        _state.value = now.copy(status = ActivityPinsStatus.Failed)
                    }
                }
            }
        }
    }

    /** Coalesces re-reads for [serverId] within [ACTIVITY_PINS_REFETCH_DEBOUNCE_MS]. */
    fun requestRefetch(serverId: String?) {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            requestRefetchLocked(cleanServerId)
        }
    }

    private fun requestRefetchLocked(serverId: String) {
        val current = _state.value
        if (current.serverId != serverId || current.status == ActivityPinsStatus.Idle) return
        if (!isFlagEnabled(ServerId(serverId))) {
            clearLocked()
            return
        }
        if (!isServerActive(serverId)) return
        refetchJob?.cancel()
        refetchJob =
            scope.launch {
                delay(ACTIVITY_PINS_REFETCH_DEBOUNCE_MS)
                val shouldRun =
                    synchronized(lock) {
                        refetchJob = null
                        val now = _state.value
                        now.serverId == serverId &&
                            now.status != ActivityPinsStatus.Idle &&
                            isServerActive(serverId) &&
                            isFlagEnabled(ServerId(serverId))
                    }
                if (shouldRun) {
                    loadNow(serverId, DataRequestPriority.Background)
                }
            }
    }

    /** Handles realtime `activity_pins:updated` for [serverId]. */
    fun onActivityPinsUpdated(serverId: String) {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        if (!isFlagEnabled(ServerId(cleanServerId))) {
            resetServer(cleanServerId)
            return
        }
        requestRefetch(cleanServerId)
    }

    /** Refetches pins after realtime reconnect when active and enabled for [serverId]. */
    fun onRealtimeReconnected(serverId: String?) {
        requestRefetch(serverId)
    }

    /** Reacts to runtime `activity_pins_v0` changes for [serverId]. */
    fun onFlagStateChanged(
        serverId: String?,
        enabled: Boolean,
        loadWhenEnabled: Boolean = false,
    ) {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        if (!enabled) {
            if (cleanServerId != null) resetServer(cleanServerId) else clear()
            return
        }
        if (loadWhenEnabled && cleanServerId != null) {
            ensureLoaded(cleanServerId)
        }
    }

    /** Pins [item] at the top of [serverId]'s Pinned group; rolls back on refusal/failure. */
    suspend fun pinRow(serverId: String, item: InboxItem): PinActivityOutcome {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return PinActivityOutcome.Failed
        val ref = activityPinRefOf(item) ?: return PinActivityOutcome.Failed
        val key = item.key
        val precheck =
            synchronized(lock) {
                val now = _state.value
                if (now.serverId != cleanServerId) return@synchronized PinActivityOutcome.Failed
                if (now.pins.any { it.key == key }) return@synchronized PinActivityOutcome.Pinned
                if (now.pins.size >= ACTIVITY_PINS_MAX) return@synchronized PinActivityOutcome.Full
                val nextPins = insertedAt(now.pins, ActivityPinRow(key = key, item = item, placeholder = false), 0)
                _state.value = now.copy(pins = nextPins, awaitedKeys = now.awaitedKeys - key)
                null
            }
        if (precheck != null) return precheck
        val outcome = sendPin(cleanServerId, ref)
        if (outcome != PinActivityOutcome.Pinned) {
            synchronized(lock) {
                val now = _state.value
                if (now.serverId == cleanServerId) {
                    _state.value = now.copy(pins = withoutKey(now.pins, key))
                }
            }
        } else if (item.kind == InboxItemKind.Thread && item.isFollowing == false) {
            val threadId = (item.threadChannelId ?: item.channelId).value
            onThreadAutoFollowed?.invoke(cleanServerId, threadId)
        }
        return outcome
    }

    /**
     * Pins an open thread or task conversation by [threadChannelId]. If [listedInboxItems] already
     * holds its row, pins it immediately; otherwise marks its key awaited until the post-write
     * refetch brings the row in.
     */
    suspend fun pinThread(
        serverId: String,
        threadChannelId: String,
        listedInboxItems: List<InboxItem> = emptyList(),
    ): PinActivityOutcome {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return PinActivityOutcome.Failed
        val cleanThreadId = threadChannelId.trim().takeIf { it.isNotEmpty() } ?: return PinActivityOutcome.Failed
        val key = threadPinKey(cleanThreadId)
        val existingRow =
            listedInboxItems.firstOrNull { it.key == key }
                ?: currentInboxItems(cleanServerId).firstOrNull { it.key == key }
        if (existingRow != null) {
            return pinRow(cleanServerId, existingRow)
        }
        val precheck =
            synchronized(lock) {
                val now = _state.value
                if (now.serverId != cleanServerId) return@synchronized PinActivityOutcome.Failed
                if (now.isPinnedKey(key)) return@synchronized PinActivityOutcome.Pinned
                if (now.pins.size + now.awaitedKeys.size >= ACTIVITY_PINS_MAX) return@synchronized PinActivityOutcome.Full
                _state.value = now.copy(awaitedKeys = now.awaitedKeys + key)
                null
            }
        if (precheck != null) return precheck
        val outcome = sendPin(cleanServerId, ActivityPinRef(kind = ACTIVITY_PIN_CONVERSATION_KIND, id = cleanThreadId))
        if (outcome != PinActivityOutcome.Pinned) {
            synchronized(lock) {
                val now = _state.value
                if (now.serverId == cleanServerId) {
                    _state.value = now.copy(awaitedKeys = now.awaitedKeys - key)
                }
            }
        }
        return outcome
    }

    /** Unpins [item] immediately; restores it at its original slot if the write fails. */
    suspend fun unpinRow(serverId: String, item: InboxItem): Boolean {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return true
        val ref = activityPinRefOf(item) ?: return true
        val key = item.key
        val removed =
            synchronized(lock) {
                val now = _state.value
                if (now.serverId != cleanServerId) return@synchronized null
                val index = now.pins.indexOfFirst { it.key == key }
                if (index < 0) return@synchronized null
                val pin = now.pins[index]
                _state.value = now.copy(pins = withoutKey(now.pins, key), awaitedKeys = now.awaitedKeys - key)
                index to pin
            } ?: return true
        val result = enqueueWrite(cleanServerId) { repository.unpin(ServerId(cleanServerId), ref) }
        val succeeded = result is DataResult.Content || result is DataResult.Empty
        if (!succeeded) {
            synchronized(lock) {
                val now = _state.value
                if (now.serverId == cleanServerId) {
                    _state.value = now.copy(pins = insertedAt(now.pins, removed.second, removed.first))
                }
            }
        }
        return succeeded
    }

    /** Unpins an open thread or task conversation by [threadChannelId] (including awaited pins). */
    suspend fun unpinThread(serverId: String, threadChannelId: String): Boolean {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return true
        val cleanThreadId = threadChannelId.trim().takeIf { it.isNotEmpty() } ?: return true
        val key = threadPinKey(cleanThreadId)
        val pinnedRow =
            synchronized(lock) {
                val now = _state.value
                if (now.serverId != cleanServerId) null else now.pins.firstOrNull { it.key == key }
            }
        if (pinnedRow != null) {
            return unpinRow(cleanServerId, pinnedRow.item)
        }
        val wasAwaited =
            synchronized(lock) {
                val now = _state.value
                if (now.serverId != cleanServerId || key !in now.awaitedKeys) {
                    false
                } else {
                    _state.value = now.copy(awaitedKeys = now.awaitedKeys - key)
                    true
                }
            }
        if (!wasAwaited) return true
        val ref = ActivityPinRef(kind = ACTIVITY_PIN_CONVERSATION_KIND, id = cleanThreadId)
        val result = enqueueWrite(cleanServerId) { repository.unpin(ServerId(cleanServerId), ref) }
        val succeeded = result is DataResult.Content || result is DataResult.Empty
        if (!succeeded) {
            synchronized(lock) {
                val now = _state.value
                if (now.serverId == cleanServerId) {
                    _state.value = now.copy(awaitedKeys = now.awaitedKeys + key)
                }
            }
        }
        return succeeded
    }

    /**
     * Reorders the pins named by [orderedKeys] in place (leaving hidden pins untouched). Restores
     * the last server-settled order if the write fails and no later reorder is in flight.
     */
    suspend fun reorder(serverId: String, orderedKeys: List<String>): Boolean {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return true
        val (writesRef, after, refs) =
            synchronized(lock) {
                val now = _state.value
                if (now.serverId != cleanServerId) return@synchronized null
                val next = reorderedPins(now.pins, orderedKeys)
                if (next === now.pins) return@synchronized null
                val writes = writesOfLocked(cleanServerId)
                if (writes.pendingMoves == 0) {
                    writes.settledOrder = now.pins.map { it.key }
                }
                writes.pendingMoves += 1
                _state.value = now.copy(pins = next)
                Triple(writes, next, next.mapNotNull { activityPinRefOf(it.item) })
            } ?: return true
        val result = enqueueWrite(cleanServerId) { repository.reorder(ServerId(cleanServerId), refs) }
        val landed = result is DataResult.Content || result is DataResult.Empty
        return synchronized(lock) {
            if (writesByServer[cleanServerId] !== writesRef) return@synchronized landed
            writesRef.pendingMoves = (writesRef.pendingMoves - 1).coerceAtLeast(0)
            if (landed) {
                writesRef.settledOrder = after.map { it.key }
            } else if (writesRef.pendingMoves == 0) {
                val now = _state.value
                if (now.serverId == cleanServerId) {
                    _state.value = now.copy(pins = reorderedPins(now.pins, writesRef.settledOrder))
                }
            }
            landed || writesRef.pendingMoves > 0
        }
    }

    /** Unpins a placeholder pin (which Done cannot mark); returns null if [item] is not a placeholder pin. */
    suspend fun unpinPlaceholder(serverId: String, item: InboxItem): Boolean? {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        val isPlaceholder =
            synchronized(lock) {
                val now = _state.value
                now.serverId == cleanServerId &&
                    now.pins.any { it.key == item.key && it.placeholder }
            }
        return if (isPlaceholder) unpinRow(cleanServerId, item) else null
    }

    /**
     * Captures a pinned row's current slot before an object Done that can be undone; calling the
     * returned callback re-inserts the pin at its original index and sends `PUT` (plus `PUT /order`
     * when `index > 0`). Returns null when [item] is not currently pinned.
     */
    fun rememberPinForUndo(serverId: String, item: InboxItem): (() -> Unit)? {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        val ref = activityPinRefOf(item) ?: return null
        val captured =
            synchronized(lock) {
                val now = _state.value
                if (now.serverId != cleanServerId) return@synchronized null
                val index = now.pins.indexOfFirst { it.key == item.key }
                if (index < 0) return@synchronized null
                Triple(index, now.pins[index], now.pins)
            } ?: return null
        val (originalIndex, originalPin, beforePins) = captured
        return {
            val orderRefs =
                synchronized(lock) {
                    val now = _state.value
                    val nextPins =
                        if (now.serverId == cleanServerId) {
                            insertedAt(now.pins, originalPin, originalIndex).also { updated ->
                                _state.value = now.copy(pins = updated)
                            }
                        } else {
                            beforePins
                        }
                    nextPins.mapNotNull { activityPinRefOf(it.item) }
                }
            enqueueWriteAsync(cleanServerId) {
                val pinResult = repository.pin(ServerId(cleanServerId), ref)
                if (pinResult !is DataResult.Content && pinResult !is DataResult.Empty) {
                    return@enqueueWriteAsync pinResult
                }
                if (originalIndex > 0 && orderRefs.size > 1) {
                    repository.reorder(ServerId(cleanServerId), orderRefs)
                } else {
                    pinResult
                }
            }
        }
    }

    /**
     * Removes a pinned row immediately when a local Done commits (the server unpins on every Done
     * route). Bumps the write generation so an overlapping stale read cannot resurrect the pin.
     */
    fun onLocalDoneCommitted(serverId: String?, itemKey: String) {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            val now = _state.value
            if (now.serverId != cleanServerId) return
            val hadPin = now.pins.any { it.key == itemKey } || itemKey in now.awaitedKeys
            if (!hadPin) return
            writesOfLocked(cleanServerId).writeGeneration += 1L
            _state.value =
                now.copy(
                    pins = withoutKey(now.pins, itemKey),
                    awaitedKeys = now.awaitedKeys - itemKey,
                )
        }
    }

    /** Removes a pinned thread/task immediately when unfollowed locally (server unpins on unfollow). */
    fun onLocalThreadUnfollowed(serverId: String?, threadChannelId: String) {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val key = threadPinKey(threadChannelId)
        onLocalDoneCommitted(cleanServerId, key)
    }

    /** Overlays fresh [inboxItems] from `SharedActivityStore` onto matching pinned row copies. */
    fun overlayInboxItems(serverId: String, inboxItems: List<InboxItem>) {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        if (inboxItems.isEmpty()) return
        synchronized(lock) {
            val now = _state.value
            if (now.serverId != cleanServerId || now.pins.isEmpty()) return
            val overlaid = overlayWithInboxItems(now.pins, inboxItems)
            if (overlaid !== now.pins) {
                _state.value = now.copy(pins = overlaid)
            }
        }
    }

    /**
     * Applies a local Mark as read / unread to a pinned row's copy immediately. Returns a rollback
     * callback (restoring the previous pin item and requesting a refetch) if a pin changed, else null.
     */
    fun applyLocalRead(serverId: String?, itemKey: String, read: Boolean): (() -> Unit)? {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val previousItem =
            synchronized(lock) {
                val now = _state.value
                if (now.serverId != cleanServerId || now.pins.isEmpty()) return@synchronized null
                var prior: InboxItem? = null
                val nextPins =
                    now.pins.map { pin ->
                        if (pin.key != itemKey) return@map pin
                        val nextItem =
                            if (read) {
                                readItemIfUnread(pin.item)
                            } else {
                                unreadItemIfSupported(pin.item)
                            }
                        if (nextItem === pin.item) {
                            pin
                        } else {
                            prior = pin.item
                            pin.copy(item = nextItem)
                        }
                    }
                if (prior != null) _state.value = now.copy(pins = nextPins)
                prior
            } ?: return null
        return {
            synchronized(lock) {
                val now = _state.value
                if (now.serverId == cleanServerId && now.pins.any { it.key == itemKey }) {
                    _state.value =
                        now.copy(
                            pins = now.pins.map { pin -> if (pin.key == itemKey) pin.copy(item = previousItem) else pin }
                        )
                }
            }
            requestRefetch(cleanServerId)
        }
    }

    /** Applies Mark all read to every unread pinned row copy for [serverId]. */
    fun applyMarkAllRead(serverId: String?): (() -> Unit)? {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val previousByKey =
            synchronized(lock) {
                val now = _state.value
                if (now.serverId != cleanServerId || now.pins.isEmpty()) return@synchronized null
                val changed = mutableMapOf<String, InboxItem>()
                val nextPins =
                    now.pins.map { pin ->
                        val nextItem = readItemIfUnread(pin.item)
                        if (nextItem === pin.item) {
                            pin
                        } else {
                            changed[pin.key] = pin.item
                            pin.copy(item = nextItem)
                        }
                    }
                if (changed.isNotEmpty()) _state.value = now.copy(pins = nextPins)
                changed.takeIf { it.isNotEmpty() }
            } ?: return null
        return {
            synchronized(lock) {
                val now = _state.value
                if (now.serverId == cleanServerId && now.pins.isNotEmpty()) {
                    _state.value =
                        now.copy(
                            pins =
                                now.pins.map { pin ->
                                    val prior = previousByKey[pin.key]
                                    if (prior != null) pin.copy(item = prior) else pin
                                }
                        )
                }
            }
            requestRefetch(cleanServerId)
        }
    }

    /**
     * Patches a channel's display name and/or visibility (`channelType`) on every matching pinned
     * row (both live listed items and placeholder/unlisted `place` rows) for [serverId].
     */
    fun applyChannelMetadataUpdated(
        serverId: ServerId,
        channelId: ChannelId,
        newName: String? = null,
        channelType: String? = null,
    ) {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanChannelId = channelId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanName = newName?.trim()?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }
        val cleanType = channelType?.trim()?.lowercase()?.takeIf { it == "channel" || it == "private" || it == "joint" }
        if (cleanName == null && cleanType == null) return
        synchronized(lock) {
            val now = _state.value
            if (now.serverId != cleanServerId || now.pins.isEmpty()) return@synchronized
            var changed = false
            val nextPins =
                now.pins.map { pin ->
                    val nextItem = pin.item.withChannelMetadata(channelId, newName = cleanName, channelType = cleanType)
                    val nextPlace = pin.place?.withChannelMetadata(cleanChannelId, newName = cleanName, channelType = cleanType)
                    if (nextItem === pin.item && nextPlace === pin.place) {
                        pin
                    } else {
                        changed = true
                        pin.copy(item = nextItem, place = nextPlace)
                    }
                }
            if (changed) _state.value = now.copy(pins = nextPins)
        }
    }

    /**
     * Patches the renamed channel's display name on every matching pinned row (both live listed
     * items and placeholder/unlisted `place` rows) for [serverId].
     */
    fun applyChannelRenamed(
        serverId: ServerId,
        channelId: ChannelId,
        newName: String,
    ) = applyChannelMetadataUpdated(serverId = serverId, channelId = channelId, newName = newName)

    /** Drops stored pins and queued writes for [serverId]. */
    fun resetServer(serverId: String) {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            writesByServer.remove(cleanServerId)
            if (_state.value.serverId == cleanServerId) {
                readGeneration += 1L
                loadJob?.cancel()
                loadJob = null
                refetchJob?.cancel()
                refetchJob = null
                _state.value = SharedActivityPinsState()
            }
        }
    }

    /** Forgets everything and cancels every job, timer, and queued write (logout, flag-off, tests). */
    fun clear() {
        synchronized(lock) {
            clearLocked()
        }
    }

    private fun clearLocked() {
        readGeneration += 1L
        loadJob?.cancel()
        loadJob = null
        refetchJob?.cancel()
        refetchJob = null
        channelEntityObserveJob?.cancel()
        channelEntityObserveJob = null
        writesByServer = mutableMapOf()
        if (_state.value != SharedActivityPinsState()) {
            _state.value = SharedActivityPinsState()
        }
    }

    private suspend fun sendPin(serverId: String, ref: ActivityPinRef): PinActivityOutcome =
        when (val result = enqueueWrite(serverId) { repository.pin(ServerId(serverId), ref) }) {
            is DataResult.Content,
            is DataResult.Empty -> PinActivityOutcome.Pinned
            is DataResult.Error ->
                if (result.error.serverCode == ACTIVITY_PINS_ERROR_FULL) {
                    PinActivityOutcome.Full
                } else {
                    PinActivityOutcome.Failed
                }
            is DataResult.NoPermission -> PinActivityOutcome.Failed
        }

    private suspend fun enqueueWrite(
        serverId: String,
        send: suspend () -> DataResult<Unit>,
    ): DataResult<Unit> = enqueueWriteAsync(serverId, send).await()

    private fun enqueueWriteAsync(
        serverId: String,
        send: suspend () -> DataResult<Unit>,
    ): Deferred<DataResult<Unit>> {
        val deferred = CompletableDeferred<DataResult<Unit>>()
        synchronized(lock) {
            val writes = writesOfLocked(serverId)
            writes.inFlight += 1
            writes.writeGeneration += 1L
            val previousTail = writes.queueTail
            val writeJob =
                scope.launch {
                    try {
                        previousTail?.join()
                        val stillValid = synchronized(lock) { writesByServer[serverId] === writes }
                        if (!stillValid) {
                            deferred.complete(DataResult.Error(ScreenError(code = "pins_reset", retryable = false, traceId = null)))
                            return@launch
                        }
                        val outcome =
                            try {
                                send()
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (_: Throwable) {
                                DataResult.Error(ScreenError(code = "network", retryable = true, traceId = null))
                            }
                        deferred.complete(outcome)
                    } catch (cancellation: CancellationException) {
                        deferred.cancel(cancellation)
                        throw cancellation
                    } finally {
                        synchronized(lock) {
                            writes.inFlight = (writes.inFlight - 1).coerceAtLeast(0)
                            writes.writeGeneration += 1L
                            if (writesByServer[serverId] === writes && writes.inFlight == 0) {
                                requestRefetchLocked(serverId)
                            }
                        }
                    }
                }
            writes.queueTail = writeJob
        }
        return deferred
    }
}

private fun withoutKey(pins: List<ActivityPinRow>, key: String): List<ActivityPinRow> =
    if (pins.any { it.key == key }) pins.filterNot { it.key == key } else pins

private fun insertedAt(
    pins: List<ActivityPinRow>,
    pin: ActivityPinRow,
    index: Int,
): List<ActivityPinRow> {
    val rest = withoutKey(pins, pin.key)
    val clamped = index.coerceIn(0, rest.size)
    return buildList(rest.size + 1) {
        addAll(rest.subList(0, clamped))
        add(pin)
        addAll(rest.subList(clamped, rest.size))
    }
}

internal fun reorderedPins(
    pins: List<ActivityPinRow>,
    orderedKeys: List<String>,
): List<ActivityPinRow> {
    if (pins.size < 2 || orderedKeys.isEmpty()) return pins
    val byKey = pins.associateBy { it.key }
    val nextNamed = orderedKeys.mapNotNull { byKey[it] }.distinctBy { it.key }
    if (nextNamed.isEmpty()) return pins
    val namedKeys = nextNamed.mapTo(HashSet()) { it.key }
    var cursor = 0
    val reordered =
        pins.map { pin ->
            if (pin.key in namedKeys) nextNamed[cursor++] else pin
        }
    return if (reordered.indices.all { i -> reordered[i] === pins[i] }) pins else reordered
}

private fun overlayWithInboxItems(
    pins: List<ActivityPinRow>,
    inboxItems: List<InboxItem>,
): List<ActivityPinRow> {
    if (pins.isEmpty() || inboxItems.isEmpty()) return pins
    val byKey = inboxItems.associateBy { it.key }
    var changed = false
    val next =
        pins.map { pin ->
            val live = byKey[pin.key] ?: return@map pin
            if (live == pin.item && !pin.placeholder) {
                pin
            } else {
                changed = true
                ActivityPinRow(key = pin.key, item = live, placeholder = false, place = null)
            }
        }
    return if (changed) next else pins
}

private fun readItemIfUnread(item: InboxItem): InboxItem =
    if (item.unreadCount > 0 || item.hasMention || item.markedUnread) {
        item.copy(
            unreadCount = 0,
            hasMention = false,
            markedUnread = false,
            firstUnreadMessageId = null,
        )
    } else {
        item
    }

private fun List<ActivityPinRow>.overlayCanonicalChannelEntities(
    serverId: String,
    entityState: ChannelEntityStoreState,
): List<ActivityPinRow> {
    if (isEmpty() || (entityState.byChannel.isEmpty() && entityState.pendingPatches.isEmpty())) {
        return this
    }
    var changed = false
    val next =
        map { pin ->
            val nextItem = pin.item.withCanonicalChannelEntities(serverId, entityState)
            val nextPlace = pin.place?.withCanonicalChannelEntities(serverId, entityState)
            if (nextItem === pin.item && nextPlace === pin.place) {
                pin
            } else {
                changed = true
                pin.copy(item = nextItem, place = nextPlace)
            }
        }
    return if (changed) next else this
}

private fun ActivityPinPlace.withCanonicalChannelEntities(
    serverId: String,
    entityState: ChannelEntityStoreState,
): ActivityPinPlace =
    when (kind) {
        "channel" -> {
            val cleanId = channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return this
            if (channelType == "dm" || loungeAgent != null || isAgentLoungeSlug(channelName)) return this
            val entity = entityState.entityOf(serverId, cleanId)?.takeIf { it.loungeAgentId == null && !isAgentLoungeSlug(it.name) }
            val pending = if (entity == null) entityState.pendingPatchOf(serverId, cleanId)?.takeUnless { isAgentLoungeSlug(it.name) } else null
            val nextName =
                (entity?.name ?: pending?.name)?.let { resolved ->
                    if (channelName?.trim()?.removePrefix("#")?.trim() == resolved) channelName else resolved
                } ?: channelName
            val nextType = entity?.channelType ?: pending?.channelType ?: channelType
            if (nextName != channelName || nextType != channelType) {
                copy(channelName = nextName, channelType = nextType)
            } else {
                this
            }
        }
        "thread",
        "task" -> {
            val cleanParentId = parentChannelId?.trim()?.takeIf { it.isNotEmpty() } ?: return this
            if (parentChannelType == "dm" || loungeAgent != null || isAgentLoungeSlug(parentChannelName)) return this
            val entity = entityState.entityOf(serverId, cleanParentId)?.takeIf { it.loungeAgentId == null && !isAgentLoungeSlug(it.name) }
            val pending = if (entity == null) entityState.pendingPatchOf(serverId, cleanParentId)?.takeUnless { isAgentLoungeSlug(it.name) } else null
            val nextName =
                (entity?.name ?: pending?.name)?.let { resolved ->
                    if (parentChannelName?.trim()?.removePrefix("#")?.trim() == resolved) parentChannelName else resolved
                } ?: parentChannelName
            val nextType = entity?.channelType ?: pending?.channelType ?: parentChannelType
            if (nextName != parentChannelName || nextType != parentChannelType) {
                copy(parentChannelName = nextName, parentChannelType = nextType)
            } else {
                this
            }
        }
        else -> this
    }

private fun ActivityPinPlace.withChannelMetadata(
    channelId: String,
    newName: String? = null,
    channelType: String? = null,
): ActivityPinPlace =
    when (kind) {
        "channel" ->
            if (this.channelId?.trim() == channelId && this.channelType != "dm") {
                val nextName = newName ?: channelName
                val nextType = channelType ?: this.channelType
                if (nextName != channelName || nextType != this.channelType) {
                    copy(channelName = nextName, channelType = nextType)
                } else {
                    this
                }
            } else {
                this
            }
        "thread",
        "task" ->
            if (parentChannelId?.trim() == channelId && parentChannelType != "dm") {
                val nextName = newName ?: parentChannelName
                val nextType = channelType ?: parentChannelType
                if (nextName != parentChannelName || nextType != parentChannelType) {
                    copy(parentChannelName = nextName, parentChannelType = nextType)
                } else {
                    this
                }
            } else {
                this
            }
        else -> this
    }

private fun unreadItemIfSupported(item: InboxItem): InboxItem =
    if (item.kind == InboxItemKind.Object || item.kind == InboxItemKind.MentionAction) {
        item
    } else if (item.unreadCount > 0) {
        item
    } else {
        item.copy(unreadCount = 1)
    }
