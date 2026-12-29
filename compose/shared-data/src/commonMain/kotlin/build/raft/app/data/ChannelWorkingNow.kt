package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.AgentStatus
import build.raft.app.model.ServerId
import build.raft.app.reportUnknownTypeDropped
import kotlin.coroutines.coroutineContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Channel Tasks **Working** tab (`channel_working_now_v0`, `#wg-task-v2:#47`, `botiverse/slock#20276`):
 * what agents are actively working on in a channel right now — a task or thread of that channel,
 * and since when.
 *
 * Mirrors web `packages/shared/src/channelWorkingNow.ts`, `channelWorkingNowStore.ts`, and
 * `useChannelWorkingNow.ts`.
 */

/** How often an open, visible channel Tasks panel re-reads (`useChannelWorkingNow.ts`). */
const val WORKING_NOW_REFRESH_MS: Long = 15_000L

/** Settle delay after an agent starts or stops working so bursts coalesce into one read. */
const val WORKING_NOW_SETTLE_MS: Long = 500L

/** Minimum gap between agent-activity-triggered reads for one channel. */
const val WORKING_NOW_MIN_GAP_MS: Long = 5_000L

/** Where in a channel an agent's running turn started (`ChannelWorkingPlace`). */
sealed interface ChannelWorkingPlace {
    data class Task(val taskId: String) : ChannelWorkingPlace

    /**
     * A thread, identified by its first message; a message posted in the channel itself is the
     * thread it starts. [title] is absent when the viewer may not read that message (deleted,
     * hidden, or behind plan history).
     */
    data class Thread(
        val parentMessageId: String,
        val title: String? = null,
    ) : ChannelWorkingPlace
}

/** One active agent working in a channel (`ChannelWorkingRow`), server-ordered longest first. */
data class ChannelWorkingRow(
    val agentId: String,
    /** ISO-8601 timestamp when the agent's running turn started. */
    val since: String,
    val place: ChannelWorkingPlace,
)

/**
 * Per-channel working-now snapshot:
 * - [rows] == `null`: not loaded yet (first read pending or failed).
 * - [rows] == `emptyList()`: loaded and no agent is working here right now.
 * - [failed] == `true` while [rows] == `null`: show the first-read error state ([showsFailure]).
 *   Subsequent failures keep the previously shown [rows] without showing the error state.
 */
data class ChannelWorkingNowChannelState(
    val rows: List<ChannelWorkingRow>? = null,
    val failed: Boolean = false,
) {
    val showsFailure: Boolean get() = rows == null && failed
}

/** Composite cache key for a channel's working-now rows on a specific server. */
data class ChannelWorkingNowKey(
    val serverId: String,
    val channelId: String,
)

/** Store snapshot holding active open channels' working-now state. */
data class ChannelWorkingNowStoreState(
    val byChannel: Map<ChannelWorkingNowKey, ChannelWorkingNowChannelState> = emptyMap(),
) {
    fun forChannel(serverId: String?, channelId: String?): ChannelWorkingNowChannelState {
        val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return ChannelWorkingNowChannelState()
        val cleanChannel = channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return ChannelWorkingNowChannelState()
        return byChannel[ChannelWorkingNowKey(cleanServer, cleanChannel)] ?: ChannelWorkingNowChannelState()
    }
}

/**
 * Builds the canonical busy-agent signature for a channel's agents (web `busyKey`): changes only
 * when one of the channel's agents starts or stops `Working` / `Thinking`.
 */
@RaftCoreInternalApi
fun channelWorkingBusyKey(
    channelAgentIds: Collection<String>,
    statusOf: (String) -> AgentStatus?,
): String =
    channelAgentIds
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .filter { id ->
            val status = statusOf(id)
            status == AgentStatus.Working || status == AgentStatus.Thinking
        }
        .sorted()
        .joinToString(",")

/**
 * Returns `true` when [rows] names at least one `task` place whose `taskId` is not present in
 * [knownTaskIds] (triggering a silent channel tasks refresh so the task number & title populate).
 */
@RaftCoreInternalApi
fun channelWorkingHasMissingTask(
    rows: List<ChannelWorkingRow>,
    knownTaskIds: Set<String>,
): Boolean =
    rows.any { row ->
        val place = row.place
        place is ChannelWorkingPlace.Task && place.taskId !in knownTaskIds
    }

private val channelWorkingNowJson = Json {
    ignoreUnknownKeys = true
    isLenient = false
}

/**
 * Defensively parses a single `ChannelWorkingRow` JSON element, returning `null` for malformed
 * payloads or unknown `place.kind` values without throwing.
 */
@RaftCoreInternalApi
fun parseChannelWorkingRowJson(element: JsonElement?): ChannelWorkingRow? {
    val obj = element as? JsonObject ?: return null
    val agentId = obj.requiredWorkingString("agentId") ?: return null
    val since = obj.requiredWorkingString("since") ?: return null
    val placeObj = obj["place"] as? JsonObject ?: return null
    val kind = placeObj.requiredWorkingString("kind") ?: return null
    val place: ChannelWorkingPlace =
        when (kind) {
            "task" -> {
                val taskId = placeObj.requiredWorkingString("taskId") ?: return null
                ChannelWorkingPlace.Task(taskId = taskId)
            }
            "thread" -> {
                val parentMessageId = placeObj.requiredWorkingString("parentMessageId") ?: return null
                val titleElement = placeObj["title"]
                val title =
                    when {
                        titleElement == null || titleElement is JsonNull -> null
                        titleElement is JsonPrimitive && titleElement.isString ->
                            titleElement.content.takeIf { it.isNotBlank() }
                        else -> return null
                    }
                ChannelWorkingPlace.Thread(parentMessageId = parentMessageId, title = title)
            }
            else -> {
                reportUnknownTypeDropped("channel_working_now", "place.kind", kind)
                return null
            }
        }
    return ChannelWorkingRow(agentId = agentId, since = since, place = place)
}

/**
 * Parses `GET /api/conversations/working-now` (`{ "rows": [...] }`), preserving server order
 * (longest first) and skipping malformed/unknown entries. Returns `null` when the response body
 * is missing, invalid JSON, or has no `rows` array.
 */
@RaftCoreInternalApi
fun parseChannelWorkingNowResponseOrNull(bodyText: String?): List<ChannelWorkingRow>? {
    if (bodyText.isNullOrBlank()) return null
    val root =
        try {
            channelWorkingNowJson.parseToJsonElement(bodyText) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
    val rows = root["rows"] as? JsonArray ?: return null
    val seenAgentIds = HashSet<String>(rows.size)
    val parsed = ArrayList<ChannelWorkingRow>(rows.size)
    for (element in rows) {
        val row = parseChannelWorkingRowJson(element) ?: continue
        if (seenAgentIds.add(row.agentId)) {
            parsed.add(row)
        }
    }
    return parsed
}

private fun JsonObject.requiredWorkingString(key: String): String? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return primitive.content.trim().takeIf { it.isNotEmpty() }
}

/**
 * `GET /api/conversations/working-now?channelId=<channelId>`. Returns `null` when the request
 * fails (network error, non-2xx, or malformed body without a `rows` array) so callers keep what
 * they hold or show the first-read failure state.
 */
@RaftCoreInternalApi
suspend fun fetchChannelWorkingNow(
    networkClient: RaftNetworkClient,
    serverId: ServerId,
    channelId: String,
): List<ChannelWorkingRow>? {
    val cleanChannelId = channelId.trim().takeIf { it.isNotEmpty() } ?: return null
    val response =
        try {
            networkClient.request(
                priority = DataRequestPriority.Visible,
                path = "conversations/working-now",
                query = listOf("channelId" to cleanChannelId),
                serverIdOverride = serverId,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return null
        }
    if (!response.isSuccessful) return null
    return parseChannelWorkingNowResponseOrNull(response.bodyText)
}

/**
 * Shell-scoped controller for the Channel Tasks **Working** tab (port of web `useChannelWorkingNow`
 * + `channelWorkingNowStore`).
 *
 * Lifecycle & refresh rules:
 * - Zero network requests when [isEnabledForServer] is `false` or while hidden/backgrounded.
 * - Reads immediately when an open channel Tasks panel becomes visible while the app is foreground.
 * - Re-reads when any of the channel's agents starts or stops working ([onBusyKeyChanged]):
 *   settled by [settleMs] (500 ms) and throttled to at most once every [minGapMs] (5,000 ms).
 * - Re-reads on realtime socket reconnect ([freshness]) and every [refreshMs] (15,000 ms) while
 *   open and foreground/visible.
 * - Invokes per-registration `onRowsLoaded` callbacks after each successful read so callers can
 *   refresh channel tasks when a returned `task` place references an unloaded `taskId`.
 * - A failed read keeps previously shown rows; only a failure while `rows == null` surfaces
 *   `showsFailure`.
 * - Clears cached rows for a channel as soon as its last open panel releases, so reopening never
 *   flashes stale "now" data.
 */
class SharedChannelWorkingNowStore @RaftCoreInternalApi constructor(
    private val scope: CoroutineScope,
    private val fetchRows: suspend (ServerId, String) -> List<ChannelWorkingRow>?,
    private val isEnabledForServer: (String) -> Boolean = { true },
    private val foreground: StateFlow<Boolean> = RaftProcessForegroundGate.foreground,
    private val freshness: Flow<RaftFreshnessEvent> = RaftFreshnessSignal.events,
    private val now: () -> Long = ::defaultNowMillis,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    private val refreshMs: Long = WORKING_NOW_REFRESH_MS,
    private val settleMs: Long = WORKING_NOW_SETTLE_MS,
    private val minGapMs: Long = WORKING_NOW_MIN_GAP_MS,
) {
    private data class Registration(
        val key: ChannelWorkingNowKey,
        var visible: Boolean,
        var onRowsLoaded: ((List<ChannelWorkingRow>) -> Unit)?,
    )

    private class ChannelEntry(
        var lastBusyKey: String? = null,
    ) {
        var generation: Long = 0L
        var lastReadAtMs: Long = 0L
        var wasVisible: Boolean = false
        var settleJob: Job? = null
        var periodicJob: Job? = null
        val activeReadJobs: MutableSet<Job> = mutableSetOf()

        fun cancelTimers() {
            settleJob?.cancel()
            settleJob = null
            periodicJob?.cancel()
            periodicJob = null
        }

        fun cancelAll() {
            cancelTimers()
            val reads = activeReadJobs.toList()
            activeReadJobs.clear()
            reads.forEach { it.cancel() }
        }
    }

    private val mutableState = MutableStateFlow(ChannelWorkingNowStoreState())
    val state: StateFlow<ChannelWorkingNowStoreState> = mutableState.asStateFlow()

    private val lock = SynchronizedObject()
    private val registrations = LinkedHashMap<Any, Registration>()
    private val entries = LinkedHashMap<ChannelWorkingNowKey, ChannelEntry>()
    private var foregroundJob: Job? = null
    private var freshnessJob: Job? = null

    /**
     * Registers an open channel Tasks panel for [serverId] / [channelId]. No-op if the feature flag
     * is OFF for [serverId] (and releases any stale registration for [token]).
     */
    fun acquire(
        token: Any,
        serverId: String,
        channelId: String,
        visible: Boolean,
        initialBusyKey: String? = null,
        onRowsLoaded: ((List<ChannelWorkingRow>) -> Unit)? = null,
    ) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanChannel = channelId.trim().takeIf { it.isNotEmpty() } ?: return
        if (!isEnabledForServer(cleanServer)) {
            release(token)
            return
        }
        val key = ChannelWorkingNowKey(cleanServer, cleanChannel)
        val jobsToStart = mutableListOf<Job>()
        synchronized(lock) {
            val previous = registrations[token]
            if (previous != null && previous.key != key) {
                removeRegistrationLocked(token, jobsToStart)
            }
            registrations[token] = Registration(key = key, visible = visible, onRowsLoaded = onRowsLoaded)
            val entry = entries.getOrPut(key) { ChannelEntry(lastBusyKey = initialBusyKey) }
            if (entry.lastBusyKey == null && initialBusyKey != null) {
                entry.lastBusyKey = initialBusyKey
            }
            ensureProcessCollectorsLocked(jobsToStart)
            reconcileVisibilityLocked(key, entry, jobsToStart)
        }
        jobsToStart.forEach { it.start() }
    }

    /** Updates whether the panel registered under [token] is currently visible on screen. */
    fun setVisible(token: Any, visible: Boolean) {
        val jobsToStart = mutableListOf<Job>()
        synchronized(lock) {
            val registration = registrations[token] ?: return
            if (registration.visible == visible) return
            registration.visible = visible
            val entry = entries[registration.key] ?: return
            reconcileVisibilityLocked(registration.key, entry, jobsToStart)
        }
        jobsToStart.forEach { it.start() }
    }

    /**
     * Reports the current busy-agent signature for [serverId] / [channelId]. When it changes from
     * the previous signature, schedules a settled + throttled re-read (`max(settleMs, lastReadAt + minGapMs - now)`).
     */
    fun onBusyKeyChanged(serverId: String, channelId: String, busyKey: String) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanChannel = channelId.trim().takeIf { it.isNotEmpty() } ?: return
        if (!isEnabledForServer(cleanServer)) return
        val key = ChannelWorkingNowKey(cleanServer, cleanChannel)
        val jobsToStart = mutableListOf<Job>()
        synchronized(lock) {
            val entry = entries[key] ?: return
            if (entry.lastBusyKey == null) {
                entry.lastBusyKey = busyKey
                return
            }
            if (entry.lastBusyKey == busyKey) return
            entry.lastBusyKey = busyKey
            if (!isEffectivelyVisibleLocked(key)) return
            scheduleSettleReadLocked(key, entry, jobsToStart)
        }
        jobsToStart.forEach { it.start() }
    }

    /** Triggers an immediate re-read for an actively visible channel (e.g. pull-to-refresh on Working). */
    fun refreshNow(serverId: String, channelId: String) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanChannel = channelId.trim().takeIf { it.isNotEmpty() } ?: return
        if (!isEnabledForServer(cleanServer)) return
        val key = ChannelWorkingNowKey(cleanServer, cleanChannel)
        val readJob =
            synchronized(lock) {
                val entry = entries[key] ?: return
                prepareReadLocked(key, entry)
            }
        readJob?.start()
    }

    /** Unregisters [token]. When the last panel for a channel releases, forgets that channel's state. */
    fun release(token: Any) {
        val jobsToStart = mutableListOf<Job>()
        synchronized(lock) {
            removeRegistrationLocked(token, jobsToStart)
        }
        jobsToStart.forEach { it.start() }
    }

    /** Stops all active timers, reads, and observers and clears all cached rows. */
    fun close() {
        synchronized(lock) {
            registrations.clear()
            val allEntries = entries.values.toList()
            entries.clear()
            allEntries.forEach { it.cancelAll() }
            stopProcessCollectorsLocked()
            mutableState.value = ChannelWorkingNowStoreState()
        }
    }

    private fun removeRegistrationLocked(token: Any, jobsToStart: MutableList<Job>) {
        val removed = registrations.remove(token) ?: return
        val stillHeld = registrations.values.any { it.key == removed.key }
        if (!stillHeld) {
            entries.remove(removed.key)?.cancelAll()
            mutableState.update { current ->
                if (removed.key !in current.byChannel) current
                else current.copy(byChannel = current.byChannel - removed.key)
            }
        } else {
            entries[removed.key]?.let { reconcileVisibilityLocked(removed.key, it, jobsToStart) }
        }
        if (registrations.isEmpty()) {
            stopProcessCollectorsLocked()
        }
    }

    private fun isEffectivelyVisibleLocked(key: ChannelWorkingNowKey): Boolean =
        foreground.value && registrations.values.any { it.key == key && it.visible }

    private fun reconcileVisibilityLocked(
        key: ChannelWorkingNowKey,
        entry: ChannelEntry,
        jobsToStart: MutableList<Job>,
    ) {
        if (!isEnabledForServer(key.serverId)) {
            entry.wasVisible = false
            entry.cancelTimers()
            return
        }
        val nowVisible = isEffectivelyVisibleLocked(key)
        if (nowVisible && !entry.wasVisible) {
            entry.wasVisible = true
            prepareReadLocked(key, entry)?.let(jobsToStart::add)
            preparePeriodicLocked(key, entry)?.let(jobsToStart::add)
        } else if (!nowVisible && entry.wasVisible) {
            entry.wasVisible = false
            entry.cancelTimers()
        }
    }

    private fun scheduleSettleReadLocked(
        key: ChannelWorkingNowKey,
        entry: ChannelEntry,
        jobsToStart: MutableList<Job>,
    ) {
        if (entry.settleJob?.isActive == true) return
        val waitMs = maxOf(settleMs, entry.lastReadAtMs + minGapMs - now())
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                if (waitMs > 0L) wait(waitMs)
                val nextRead =
                    synchronized(lock) {
                        if (entries[key] !== entry) return@launch
                        entry.settleJob = null
                        if (!isEnabledForServer(key.serverId) || !isEffectivelyVisibleLocked(key)) return@launch
                        prepareReadLocked(key, entry)
                    }
                nextRead?.start()
            }
        entry.settleJob = job
        jobsToStart.add(job)
    }

    private fun preparePeriodicLocked(key: ChannelWorkingNowKey, entry: ChannelEntry): Job? {
        if (entry.periodicJob?.isActive == true) return null
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                while (true) {
                    wait(refreshMs)
                    val nextRead =
                        synchronized(lock) {
                            if (entries[key] !== entry) return@launch
                            if (!isEnabledForServer(key.serverId) || !isEffectivelyVisibleLocked(key)) {
                                entry.periodicJob = null
                                return@launch
                            }
                            prepareReadLocked(key, entry)
                        }
                    nextRead?.start()
                }
            }
        entry.periodicJob = job
        return job
    }

    private fun prepareReadLocked(key: ChannelWorkingNowKey, entry: ChannelEntry): Job? {
        if (!isEnabledForServer(key.serverId) || !isEffectivelyVisibleLocked(key)) return null
        val mine = ++entry.generation
        entry.lastReadAtMs = now()
        val readJob =
            scope.launch(start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                try {
                    val fetched =
                        try {
                            fetchRows(ServerId(key.serverId), key.channelId)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (_: Exception) {
                            null
                        }
                    val callbacks: List<(List<ChannelWorkingRow>) -> Unit> =
                        synchronized(lock) {
                            if (self != null) entry.activeReadJobs.remove(self)
                            if (entries[key] !== entry || entry.generation != mine || !isEnabledForServer(key.serverId)) {
                                return@launch
                            }
                            if (fetched != null) {
                                mutableState.update { current ->
                                    current.copy(
                                        byChannel = current.byChannel + (key to ChannelWorkingNowChannelState(rows = fetched, failed = false)),
                                    )
                                }
                                registrations.values
                                    .filter { it.key == key }
                                    .mapNotNull { it.onRowsLoaded }
                            } else {
                                mutableState.update { current ->
                                    val existing = current.byChannel[key]
                                    val next =
                                        if (existing?.rows != null) {
                                            // Keep previously shown rows on subsequent read failures.
                                            existing.copy(failed = true)
                                        } else {
                                            ChannelWorkingNowChannelState(rows = null, failed = true)
                                        }
                                    current.copy(byChannel = current.byChannel + (key to next))
                                }
                                emptyList()
                            }
                        }
                    if (fetched != null && callbacks.isNotEmpty()) {
                        callbacks.forEach { it(fetched) }
                    }
                } finally {
                    synchronized(lock) {
                        if (self != null) entry.activeReadJobs.remove(self)
                    }
                }
            }
        entry.activeReadJobs.add(readJob)
        return readJob
    }

    private fun ensureProcessCollectorsLocked(jobsToStart: MutableList<Job>) {
        if (foregroundJob == null) {
            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    foreground.collect {
                        val toStart = mutableListOf<Job>()
                        synchronized(lock) {
                            entries.forEach { (key, entry) ->
                                reconcileVisibilityLocked(key, entry, toStart)
                            }
                        }
                        toStart.forEach { it.start() }
                    }
                }
            foregroundJob = job
            jobsToStart.add(job)
        }
        if (freshnessJob == null) {
            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    freshness.collect { event ->
                        if (event.trigger != RaftFreshnessTrigger.Reconnect) return@collect
                        val targetServer = event.serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return@collect
                        val toStart = mutableListOf<Job>()
                        synchronized(lock) {
                            entries.forEach { (key, entry) ->
                                if (key.serverId == targetServer && isEnabledForServer(targetServer) && isEffectivelyVisibleLocked(key)) {
                                    prepareReadLocked(key, entry)?.let(toStart::add)
                                }
                            }
                        }
                        toStart.forEach { it.start() }
                    }
                }
            freshnessJob = job
            jobsToStart.add(job)
        }
    }

    private fun stopProcessCollectorsLocked() {
        foregroundJob?.cancel()
        foregroundJob = null
        freshnessJob?.cancel()
        freshnessJob = null
    }
}
