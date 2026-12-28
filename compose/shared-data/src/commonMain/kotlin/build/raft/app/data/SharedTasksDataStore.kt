package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ChannelId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

@RaftCoreInternalApi enum class SharedTasksDataStoreStatus {
    Idle,
    Partial,
    Loaded
}

/**
 * Immutable per-snapshot lookup indexes built lazily once per [TaskSnapshot] so thread/channel
 * projections do O(1) / O(channelTasks) lookups instead of rescanning the full server task list
 * on every composition.
 */
@RaftCoreInternalApi class SharedTasksProjectionIndex private constructor(
    private val sourceTasks: List<TaskSummary>,
    private val tasksByChannelId: Map<String, List<TaskSummary>>,
    private val tasksByChannelName: Map<String, List<TaskSummary>>,
    val unscopedTasks: List<TaskSummary>,
    /** Qualified `#channel:#number` -> status map for all non-DM tasks in the snapshot. */
    val nonDmRefStatuses: Map<String, TaskStatus>,
) {
    private val positionByTaskId: Map<TaskId, Int> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        HashMap<TaskId, Int>(sourceTasks.size).apply {
            sourceTasks.forEachIndexed { index, task ->
                if (!containsKey(task.id)) put(task.id, index)
            }
        }
    }

    private data class DerivedChannelSliceKey(
        val normalizedChannelId: String?,
        val normalizedChannelName: String?,
        val status: SharedTasksDataStoreStatus,
        val needsCanonicalRefetch: Boolean,
    )

    private val derivedChannelSliceLock = SynchronizedObject()
    private val derivedChannelSlices = HashMap<DerivedChannelSliceKey, SharedTasksProjectionSlice>()

    internal fun derivedChannelSlice(
        normalizedChannelId: String?,
        normalizedChannelName: String?,
        status: SharedTasksDataStoreStatus,
        needsCanonicalRefetch: Boolean,
    ): SharedTasksProjectionSlice {
        val key =
            DerivedChannelSliceKey(
                normalizedChannelId = normalizedChannelId,
                normalizedChannelName = normalizedChannelName,
                status = status,
                needsCanonicalRefetch = needsCanonicalRefetch,
            )
        synchronized(derivedChannelSliceLock) {
            derivedChannelSlices[key]?.let { return it }
        }
        val channelTasks =
            tasksForChannel(
                normalizedChannelId = normalizedChannelId,
                normalizedChannelName = normalizedChannelName,
            )
        val created =
            SharedTasksProjectionSlice(
                status = status,
                isExactScopeLoaded = false,
                tasks = channelTasks,
                needsCanonicalRefetch = needsCanonicalRefetch,
            ).markDerivedFromServerIndex(this)
        synchronized(derivedChannelSliceLock) {
            return derivedChannelSlices.getOrPut(key) { created }
        }
    }

    fun tasksForChannelId(channelId: String?): List<TaskSummary> {
        val raw = channelId ?: return emptyList()
        val normalized = raw.normalizedTasksStoreId() ?: return emptyList()
        val bucket = tasksByChannelId[normalized] ?: return emptyList()
        if (raw == normalized && bucket.all { it.channelId?.value == raw }) {
            return bucket
        }
        return bucket.filter { it.channelId?.value == raw }
    }

    fun tasksForChannel(
        normalizedChannelId: String?,
        normalizedChannelName: String?
    ): List<TaskSummary> {
        val byId = normalizedChannelId?.let(tasksByChannelId::get).orEmpty()
        val byName = normalizedChannelName?.let(tasksByChannelName::get).orEmpty()
        if (byId.isEmpty()) return byName
        if (byName.isEmpty()) return byId
        if (byId.size == byName.size && sameTaskInstances(byId, byName)) return byId
        val seenIds = HashSet<TaskId>(byId.size + byName.size)
        val merged = ArrayList<TaskSummary>(byId.size + byName.size)
        byId.forEach { task ->
            if (seenIds.add(task.id)) merged.add(task)
        }
        byName.forEach { task ->
            if (seenIds.add(task.id)) merged.add(task)
        }
        val order = positionByTaskId
        merged.sortBy { task -> order[task.id] ?: Int.MAX_VALUE }
        return merged
    }

    companion object {
        val Empty =
            SharedTasksProjectionIndex(
                sourceTasks = emptyList(),
                tasksByChannelId = emptyMap(),
                tasksByChannelName = emptyMap(),
                unscopedTasks = emptyList(),
                nonDmRefStatuses = emptyMap(),
            )

        fun build(tasks: List<TaskSummary>): SharedTasksProjectionIndex {
            if (tasks.isEmpty()) return Empty
            val byId = HashMap<String, MutableList<TaskSummary>>()
            val byName = HashMap<String, MutableList<TaskSummary>>()
            val unscoped = ArrayList<TaskSummary>()
            val refStatuses = LinkedHashMap<String, TaskStatus>(tasks.size)
            tasks.forEach { task ->
                val cid = task.channelId?.value.normalizedTasksStoreId()
                val cname = task.channelName.normalizedTasksChannelName()
                if (cid != null) {
                    byId.getOrPut(cid) { ArrayList() }.add(task)
                }
                if (cname != null) {
                    byName.getOrPut(cname) { ArrayList() }.add(task)
                }
                if (task.channelId == null && task.channelName.isNullOrBlank()) {
                    unscoped.add(task)
                }
                val number = task.taskNumber?.takeIf { it > 0 }
                if (number != null && task.channelType != "dm") {
                    val keyName = cname?.trim()?.takeIf { it.isNotEmpty() }
                    if (keyName != null) {
                        refStatuses["#${keyName.lowercase()}:#$number"] = task.status
                    }
                }
            }
            return SharedTasksProjectionIndex(
                sourceTasks = tasks,
                tasksByChannelId = byId,
                tasksByChannelName = byName,
                unscopedTasks = unscoped,
                nonDmRefStatuses = refStatuses,
            )
        }
    }
}

/**
 * Lazily-built per-[SharedTasksProjectionSlice] lookup index for thread/channel rendering
 * (`#wg-mobile-sync:#474`): built in a single pass the first time a slice is projected on a route
 * and reused in O(1) / O(|references|) across subsequent thread opens and channel switches instead
 * of rescanning thousands of tasks on the main thread.
 */
@RaftCoreInternalApi class SharedTasksSliceThreadLookup private constructor(
    val sourceTaskListsByMessageId: Map<String, List<TaskSummary>>,
    val statusesByNumber: Map<Int, TaskStatus>,
    val indicesByMessageId: Map<String, List<Int>>,
    val indicesByTaskId: Map<String, List<Int>>,
    val indicesByTaskNumber: Map<Int, List<Int>>,
) {
    companion object {
        val Empty =
            SharedTasksSliceThreadLookup(
                sourceTaskListsByMessageId = emptyMap(),
                statusesByNumber = emptyMap(),
                indicesByMessageId = emptyMap(),
                indicesByTaskId = emptyMap(),
                indicesByTaskNumber = emptyMap(),
            )

        fun build(tasks: List<TaskSummary>): SharedTasksSliceThreadLookup {
            if (tasks.isEmpty()) return Empty
            val sourceListsRaw = LinkedHashMap<String, MutableList<TaskSummary>>()
            val statuses = LinkedHashMap<Int, TaskStatus>()
            val byMessageId = HashMap<String, MutableList<Int>>()
            val byTaskId = HashMap<String, MutableList<Int>>(tasks.size)
            val byTaskNumber = HashMap<Int, MutableList<Int>>(tasks.size)
            tasks.forEachIndexed { index, task ->
                val rawAnchor = if (task.sourceMessageReported) task.sourceMessageId?.value else task.messageId?.value
                val anchor = rawAnchor?.trim()?.takeIf { it.isNotBlank() && it != task.id.value }
                if (anchor != null) {
                    sourceListsRaw.getOrPut(anchor) { ArrayList(2) }.add(task)
                }
                val num = task.taskNumber
                if (num != null) {
                    if (num > 0) {
                        statuses[num] = task.status
                    }
                    byTaskNumber.getOrPut(num) { ArrayList(1) }.add(index)
                }
                val mid = task.messageId?.value?.trim()?.takeIf { it.isNotBlank() }
                if (mid != null) {
                    byMessageId.getOrPut(mid) { ArrayList(1) }.add(index)
                }
                val tid = task.id.value.trim().takeIf { it.isNotBlank() }
                if (tid != null) {
                    byTaskId.getOrPut(tid) { ArrayList(1) }.add(index)
                }
            }
            val sourceLists =
                if (sourceListsRaw.isEmpty()) {
                    emptyMap()
                } else {
                    sourceListsRaw.mapValues { (_, list) ->
                        if (list.size <= 1) list else list.distinctBy { it.id }.sortedBy { it.taskNumber ?: Int.MAX_VALUE }
                    }
                }
            return SharedTasksSliceThreadLookup(
                sourceTaskListsByMessageId = sourceLists,
                statusesByNumber = statuses,
                indicesByMessageId = byMessageId,
                indicesByTaskId = byTaskId,
                indicesByTaskNumber = byTaskNumber,
            )
        }
    }
}

@RaftCoreInternalApi data class SharedTasksProjectionSlice(
    val status: SharedTasksDataStoreStatus = SharedTasksDataStoreStatus.Idle,
    val isExactScopeLoaded: Boolean = false,
    val tasks: List<TaskSummary> = emptyList(),
    val needsCanonicalRefetch: Boolean = false
) {
    @Volatile
    private var attachedIndexProvider: (() -> SharedTasksProjectionIndex)? = null
    @Volatile
    private var serverOriginIndex: SharedTasksProjectionIndex? = null
    private val fallbackIndex: SharedTasksProjectionIndex by lazy(LazyThreadSafetyMode.PUBLICATION) {
        SharedTasksProjectionIndex.build(tasks)
    }

    @RaftCoreInternalApi
    val threadLookup: SharedTasksSliceThreadLookup by lazy(LazyThreadSafetyMode.PUBLICATION) {
        SharedTasksSliceThreadLookup.build(tasks)
    }

    @RaftCoreInternalApi
    val projectionIndex: SharedTasksProjectionIndex
        get() = attachedIndexProvider?.invoke() ?: fallbackIndex

    @RaftCoreInternalApi
    fun sharesOriginServerIndex(serverSlice: SharedTasksProjectionSlice): Boolean {
        val origin = serverOriginIndex ?: return false
        return origin === serverSlice.projectionIndex
    }

    internal fun attachIndexProvider(provider: () -> SharedTasksProjectionIndex): SharedTasksProjectionSlice {
        attachedIndexProvider = provider
        return this
    }

    internal fun markDerivedFromServerIndex(index: SharedTasksProjectionIndex): SharedTasksProjectionSlice {
        serverOriginIndex = index
        return this
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SharedTasksProjectionSlice) return false
        if (status != other.status) return false
        if (isExactScopeLoaded != other.isExactScopeLoaded) return false
        if (needsCanonicalRefetch != other.needsCanonicalRefetch) return false
        return tasks === other.tasks || tasks == other.tasks
    }

    override fun hashCode(): Int {
        var result = status.hashCode()
        result = 31 * result + isExactScopeLoaded.hashCode()
        result = 31 * result + tasks.hashCode()
        result = 31 * result + needsCanonicalRefetch.hashCode()
        return result
    }
}

private fun sameTaskInstances(a: List<TaskSummary>, b: List<TaskSummary>): Boolean {
    for (i in a.indices) {
        if (a[i] !== b[i]) return false
    }
    return true
}

@RaftCoreInternalApi data class SharedTaskNotificationRoute(
    val serverId: String,
    val channelId: ChannelId
)

/** One personal task fact keyed by its canonical message, with every local open route retained. */
@RaftCoreInternalApi data class SharedTaskNotificationProjection(
    val taskId: TaskId,
    val messageId: MessageId,
    val revision: Long?,
    val routes: List<SharedTaskNotificationRoute>
)

private data class SharedTasksChannelKey(
    val serverId: String,
    val channelId: String? = null,
    val channelName: String? = null
)

private data class SharedTasksDataStoreState(
    val ownerIdentityBound: Boolean = false,
    val ownerIdentity: String? = null,
    val serverSnapshots: Map<String, TaskSnapshot> = emptyMap(),
    val serverSnapshotStatuses: Map<String, SharedTasksDataStoreStatus> = emptyMap(),
    val serverSnapshotRevisions: Map<String, Long> = emptyMap(),
    val authoritativeServerSnapshotRevisions: Map<String, Long> = emptyMap(),
    val channelSnapshots: Map<SharedTasksChannelKey, TaskSnapshot> = emptyMap(),
    val channelSnapshotStatuses: Map<SharedTasksChannelKey, SharedTasksDataStoreStatus> = emptyMap(),
    val channelSnapshotRevisions: Map<SharedTasksChannelKey, Long> = emptyMap(),
    /**
     * Per-channel live snapshot commit counter (`2L, 3L, ...` on each committed `Channel` snapshot;
     * absent while only an offline stand-in is shown). Used by [SharedTasksDataStore.liveChannelReplyCountEpochFlow]
     * so visible rows retry reply-count hydration after live loads/refreshes without looping on
     * reply-count-only updates or unrelated channel traffic.
     */
    val channelLiveRefreshCounts: Map<SharedTasksChannelKey, Long> = emptyMap(),
    /**
     * Read-only disk-cached channel snapshots pre-warmed before a durable conversation first frame
     * (#proj-mobile:#687). Consulted ONLY when both [channelSnapshots] and [serverSnapshots] are
     * absent; never persisted back, never treated as authoritative, and dropped as soon as any
     * live channel or server snapshot arrives or access is revoked.
     */
    val offlineChannelStandIns: Map<SharedTasksChannelKey, TaskSnapshot> = emptyMap(),
    val projectionRevision: Long = 0L,
    val mutationRevision: Long = 0L,
    val taskMutations: Map<SharedTasksTaskKey, SharedTasksTaskMutation> = emptyMap(),
    val nextStatusMutationId: Long = 0L,
    val statusMutations: Map<SharedTasksTaskKey, SharedTasksStatusMutationPermit> = emptyMap(),
    val canonicalTaskFacts: Map<TaskId, TaskSummary> = emptyMap(),
    val taskProjectionRoutes: Map<SharedTasksTaskKey, SharedTasksProjectionRoute> = emptyMap(),
    val canonicalConflicts: Set<TaskId> = emptySet()
)

private data class SharedTasksTaskKey(
    val serverId: String,
    val taskId: TaskId
)

private data class SharedTasksTaskMutation(
    val revision: Long,
    val task: TaskSummary?,
    val deletedChannelId: String? = null
)

/** One incremental-sync `task` change for [SharedTasksDataStore.applySyncedTaskChangesForCurrentOwner]. */
@RaftCoreInternalApi sealed interface SharedSyncedTaskMutation {
    data class Upsert(val task: TaskSummary) : SharedSyncedTaskMutation

    data class Delete(val channelId: ChannelId, val taskId: TaskId) : SharedSyncedTaskMutation
}

/** Result of applying a batch of incremental-sync `task` changes to [SharedTasksDataStore]. */
@RaftCoreInternalApi data class SharedSyncedTaskApplyResult(
    val outcomes: List<SharedTaskFactFoldOutcome> = emptyList(),
    val conflictedChannelIds: Set<String> = emptySet(),
)

/** The task scopes currently held in memory for one server (for incremental sync resnapshots). */
@RaftCoreInternalApi data class SharedTasksHeldScopes(
    val hasServerSnapshot: Boolean,
    val channelIds: Set<String>,
) {
    val isEmpty: Boolean
        get() = !hasServerSnapshot && channelIds.isEmpty()
}

/**
 * A point-in-time owner fence for an in-flight request (task #345, round 5):
 * the owner identity AND the store's owner generation. The identity alone is
 * insufficient: the same principal logging out and back in restores an equal
 * identity string, so a page fetched before logout could otherwise pass the
 * identity-only fence and be folded into the new session. The generation
 * increments on every [SharedTasksDataStore.clearOwnerData] and therefore
 * distinguishes those two sessions.
 */
@RaftCoreInternalApi data class SharedTasksOwnerSnapshot(
    @RaftCoreInternalApi val identity: String?,
    @RaftCoreInternalApi val generation: Long
)

@RaftCoreInternalApi data class SharedTasksStatusMutationPermit(
    @RaftCoreInternalApi val id: Long,
    @RaftCoreInternalApi val ownerIdentity: String?,
    @RaftCoreInternalApi val ownerGeneration: Long,
    val serverId: String,
    val channelId: ChannelId,
    val taskId: TaskId,
    val previousTask: TaskSummary,
    val optimisticTask: TaskSummary,
    @RaftCoreInternalApi val mutationRevision: Long
)

private data class SharedTasksTaskUpsert(
    val state: SharedTasksDataStoreState,
    val projectedTask: TaskSummary?,
    val outcome: SharedTaskFactFoldOutcome
)

private data class SharedTasksProjectionRoute(
    val channelId: ChannelId?,
    val channelName: String?,
    val canClaim: Boolean,
    /** Server-local read-only authority (joint participant history); blocks mutation routes. */
    val readOnlyReason: String? = null
)

@RaftCoreInternalApi enum class SharedTaskFactFoldOutcome {
    Accepted,
    StaleIgnored,
    Conflict
}

private data class SharedTasksSnapshotLoadKey(
    val serverId: String,
    val scope: SharedTasksScope
)

private data class SharedTaskFactFold(
    val state: SharedTasksDataStoreState,
    val projectedTask: TaskSummary?,
    val outcome: SharedTaskFactFoldOutcome
)

private fun SharedTasksDataStoreState.foldCanonicalTask(
    serverId: String,
    incoming: TaskSummary,
    authoritativeRefresh: Boolean = false
): SharedTaskFactFold {
    val key = SharedTasksTaskKey(serverId, incoming.id)
    val incomingRoute =
        SharedTasksProjectionRoute(
            channelId = incoming.channelId,
            channelName = incoming.channelName,
            canClaim = incoming.canClaim,
            readOnlyReason = incoming.readOnlyReason
        )
    val nextRoutes = taskProjectionRoutes + (key to incomingRoute)
    val route = nextRoutes[key]
    val incomingFact = incoming.withoutTaskProjectionRoute()
    val currentFact = canonicalTaskFacts[incoming.id]
    val currentlyConflicted = incoming.id in canonicalConflicts
    val revisionOrder = incomingFact.revision.compareTaskRevision(currentFact?.revision)
    val currentServerHasRoute = key in taskProjectionRoutes
    val comparableRevisions = currentFact?.revision != null && incomingFact.revision != null
    val equalRevisionConflict =
        currentFact != null &&
            revisionOrder == 0 &&
            (comparableRevisions || !currentServerHasRoute) &&
            !currentFact.hasSameCanonicalTaskFact(incomingFact)

    if (equalRevisionConflict && !(authoritativeRefresh && currentlyConflicted)) {
        val affectedServerIds =
            serverSnapshots
                .filterValues { snapshot -> snapshot.tasks.any { task -> task.id == incoming.id } }
                .keys
        val affectedChannelKeys =
            channelSnapshots
                .filterValues { snapshot -> snapshot.tasks.any { task -> task.id == incoming.id } }
                .keys
        val conflictState =
            copy(
                taskProjectionRoutes = nextRoutes,
                canonicalConflicts = canonicalConflicts + incoming.id,
                serverSnapshots = serverSnapshots.removeTaskFromAll(incoming.id),
                channelSnapshots = channelSnapshots.removeTaskFromAll(incoming.id),
                serverSnapshotStatuses =
                    serverSnapshotStatuses.mapValues { (serverId, status) ->
                        if (serverId in affectedServerIds) SharedTasksDataStoreStatus.Partial else status
                    },
                channelSnapshotStatuses =
                    channelSnapshotStatuses.mapValues { (channelKey, status) ->
                        if (channelKey in affectedChannelKeys) SharedTasksDataStoreStatus.Partial else status
                    }
            )
        return SharedTaskFactFold(conflictState, projectedTask = null, outcome = SharedTaskFactFoldOutcome.Conflict)
    }

    // A task's conversation is created without a revision bump (slock `ensureTaskConversation` only
    // sets `conversationChannelId`; its `task:updated` repeats the revision). That copy is the same
    // revision-owned fact plus the conversation: take it, or the task keeps opening as pending and
    // the first message sent into it is never shown.
    val gainsConversation =
        currentFact != null &&
            revisionOrder == 0 &&
            currentFact.conversationChannelId == null &&
            incomingFact.conversationChannelId != null
    // The same revision with its description, over a summary row that left it out: take the fuller copy.
    val gainsDescription =
        currentFact != null && revisionOrder == 0 && !currentFact.descriptionLoaded && incomingFact.descriptionLoaded
    // The same revision with full conversation details (conversationChannelId / conversationAnchored /
    // hostMessageId) over a `detail=summary` row that omitted them: take the fuller copy.
    val gainsConversationDetails =
        currentFact != null &&
            revisionOrder == 0 &&
            !currentFact.conversationDetailsLoaded &&
            incomingFact.conversationDetailsLoaded
    // The same revision with dependency fields (`after` / `before`) over a list row or older frame
    // that omitted them: take the fuller copy without triggering a conflict.
    val gainsDependencyFields =
        currentFact != null &&
            revisionOrder == 0 &&
            ((!currentFact.afterReported && incomingFact.afterReported) ||
                (!currentFact.beforeReported && incomingFact.beforeReported))
    val acceptsIncoming =
        currentFact == null ||
            revisionOrder > 0 ||
            gainsConversation ||
            gainsDescription ||
            gainsConversationDetails ||
            gainsDependencyFields ||
            (currentFact.revision == null && incomingFact.revision == null && currentServerHasRoute) ||
            (authoritativeRefresh && currentlyConflicted && revisionOrder == 0)
    if (currentlyConflicted && !acceptsIncoming) {
        return SharedTaskFactFold(
            state = copy(taskProjectionRoutes = nextRoutes),
            projectedTask = null,
            outcome = SharedTaskFactFoldOutcome.Conflict
        )
    }
    val selectedFact =
        (if (acceptsIncoming) incomingFact else currentFact).withViewerConversationFollow(
            incoming = incomingFact,
            current = currentFact,
            preferIncomingReplyCount = acceptsIncoming || revisionOrder == 0,
        )
    // A viewer-local follow value from the incoming copy updates the fact even when its revision
    // does not win (the channel list after a `task:created` of the same revision).
    val factChanged = acceptsIncoming || selectedFact != currentFact
    val nextFacts = if (factChanged) canonicalTaskFacts + (incoming.id to selectedFact) else canonicalTaskFacts
    val nextConflicts = if (acceptsIncoming) canonicalConflicts - incoming.id else canonicalConflicts
    val reprojectedServerSnapshots =
        if (factChanged) serverSnapshots.reprojectServerTask(selectedFact, nextRoutes) else serverSnapshots
    val reprojectedChannelSnapshots =
        if (factChanged) channelSnapshots.reprojectChannelTask(selectedFact, nextRoutes) else channelSnapshots
    val nextState =
        copy(
            canonicalTaskFacts = nextFacts,
            taskProjectionRoutes = nextRoutes,
            canonicalConflicts = nextConflicts,
            serverSnapshots = reprojectedServerSnapshots,
            channelSnapshots = reprojectedChannelSnapshots
        )
    return SharedTaskFactFold(
        state = nextState,
        projectedTask = selectedFact.withTaskProjectionRoute(route),
        outcome = if (acceptsIncoming) SharedTaskFactFoldOutcome.Accepted else SharedTaskFactFoldOutcome.StaleIgnored
    )
}

/**
 * `conversationFollowed` is the reader's own follow state, not a revision-owned task fact: only the
 * channel task list (`GET /tasks/channel/:id`, `withConversationFollowed`) sends it. `task:created`
 * / `task:updated` frames go to the whole audience and the server board and the status / assign
 * answers omit it, so a copy without it keeps the value already known instead of erasing it.
 */
private fun TaskSummary.withViewerConversationFollow(
    incoming: TaskSummary,
    current: TaskSummary?,
    preferIncomingReplyCount: Boolean = true,
): TaskSummary {
    val followed = incoming.conversationFollowed ?: current?.conversationFollowed
    // `GET /api/tasks/channel/:id` and `sync/changes` task rows omit `conversationReplyCount`
    // (`null` = unknown, not `0`; slock#19439). Carry forward any count already known so reloads do
    // not erase it, while still respecting an explicit `0` returned by single-task/server reads.
    val nextReplyCount =
        if (preferIncomingReplyCount) {
            incoming.conversationReplyCount ?: current?.conversationReplyCount
        } else {
            current?.conversationReplyCount
        }
    // The message a task hangs under never changes; a copy without the field (an older frame or
    // answer) keeps the one already known, so the task does not drop out of the list under its message.
    val known = listOf(this, incoming, current).firstOrNull { it?.sourceMessageReported == true }
    val source = known?.sourceMessageId ?: sourceMessageId
    val reported = known != null
    val recorded = listOf(this, incoming, current).firstOrNull { it?.sourceRecorded != null }?.sourceRecorded
    // `sourceSenderType` / `sourceSenderId` are sent only on `detail=summary` rows; keep them when a
    // full row arrives so the Tasks board's `from_my_message` relation stays intact.
    val knownSourceSender = listOf(this, incoming, current).firstOrNull { it?.sourceSenderReported == true }
    val senderType = knownSourceSender?.sourceSenderType ?: sourceSenderType
    val senderId = knownSourceSender?.sourceSenderId ?: sourceSenderId
    val senderReported = knownSourceSender != null
    // The reader's conversation unread is a board page's snapshot (slock #17919), not a
    // revision-owned fact: the newest board row says it (absent there = not followed); a copy from
    // any other source keeps the one already known.
    val knownUnread = listOf(incoming, current).firstOrNull { it?.conversationUnreadReported == true }
    val unreadCount = if (knownUnread != null) knownUnread.conversationUnreadCount else conversationUnreadCount
    val unreadReported = knownUnread != null || conversationUnreadReported
    // A task's conversation channel, pre-v2 host message, and v2 anchor are write-once / monotonic:
    // if a newer-revision `detail=summary` row arrives (omitting `conversationChannelId`,
    // `conversationAnchored`, and `hostMessageId`), carry forward what is already known so the task
    // keeps its conversation, pre-v2 "Earlier discussion", or v2 anchor without re-conflicting.
    val knownConversation =
        if (!conversationDetailsLoaded && conversationChannelId == null) {
            listOf(incoming, current).firstOrNull { it?.conversationChannelId != null }
        } else {
            null
        }
    val knownLoadedDetails =
        if (!conversationDetailsLoaded && knownConversation == null) {
            listOf(incoming, current).firstOrNull { it?.conversationDetailsLoaded == true }
        } else {
            null
        }
    val nextConversationChannelId = knownConversation?.conversationChannelId ?: conversationChannelId
    val nextConversationAnchored =
        when {
            knownConversation != null -> knownConversation.conversationAnchored
            knownLoadedDetails != null -> conversationAnchored || knownLoadedDetails.conversationAnchored
            else -> conversationAnchored
        }
    val nextConversationDetailsLoaded = conversationDetailsLoaded || knownConversation != null
    val nextHostMessageId =
        when {
            knownConversation != null -> knownConversation.hostMessageId
            knownLoadedDetails != null -> hostMessageId ?: knownLoadedDetails.hostMessageId
            else -> hostMessageId
        }
    val nextMessageId =
        when {
            knownConversation != null -> knownConversation.messageId
            knownLoadedDetails != null && (nextConversationAnchored || nextHostMessageId != null) ->
                if (nextConversationAnchored) null else nextHostMessageId
            else -> messageId
        }
    val nextParentMessageId =
        when {
            knownConversation != null -> knownConversation.parentMessageId
            knownLoadedDetails != null && (nextConversationAnchored || nextHostMessageId != null) ->
                if (nextConversationAnchored) null else nextHostMessageId
            else -> parentMessageId
        }
    val nextAfter =
        when {
            afterReported -> after
            incoming.afterReported -> incoming.after
            current?.afterReported == true -> current.after
            else -> after
        }
    val nextAfterReported = afterReported || incoming.afterReported || current?.afterReported == true
    val nextBefore =
        when {
            beforeReported -> before
            incoming.beforeReported -> incoming.before
            current?.beforeReported == true -> current.before
            else -> before
        }
    val nextBeforeReported = beforeReported || incoming.beforeReported || current?.beforeReported == true
    val nextBeforeCount =
        when {
            beforeCount != null -> beforeCount
            beforeReported -> before?.size
            incoming.beforeCount != null -> incoming.beforeCount
            incoming.beforeReported -> incoming.before?.size
            else -> current?.beforeCount
        }
    return if (
        conversationFollowed == followed &&
        conversationReplyCount == nextReplyCount &&
        conversationUnreadCount == unreadCount &&
        conversationUnreadReported == unreadReported &&
        sourceMessageId == source &&
        sourceMessageReported == reported &&
        sourceRecorded == recorded &&
        sourceSenderType == senderType &&
        sourceSenderId == senderId &&
        sourceSenderReported == senderReported &&
        conversationChannelId == nextConversationChannelId &&
        conversationAnchored == nextConversationAnchored &&
        conversationDetailsLoaded == nextConversationDetailsLoaded &&
        hostMessageId == nextHostMessageId &&
        messageId == nextMessageId &&
        parentMessageId == nextParentMessageId &&
        after == nextAfter &&
        afterReported == nextAfterReported &&
        before == nextBefore &&
        beforeReported == nextBeforeReported &&
        beforeCount == nextBeforeCount
    ) {
        this
    } else {
        copy(
            conversationFollowed = followed,
            conversationReplyCount = nextReplyCount,
            conversationUnreadCount = unreadCount,
            conversationUnreadReported = unreadReported,
            sourceMessageId = source,
            sourceMessageReported = reported,
            sourceRecorded = recorded,
            sourceSenderType = senderType,
            sourceSenderId = senderId,
            sourceSenderReported = senderReported,
            conversationChannelId = nextConversationChannelId,
            conversationAnchored = nextConversationAnchored,
            conversationDetailsLoaded = nextConversationDetailsLoaded,
            hostMessageId = nextHostMessageId,
            messageId = nextMessageId,
            parentMessageId = nextParentMessageId,
            after = nextAfter,
            afterReported = nextAfterReported,
            before = nextBefore,
            beforeReported = nextBeforeReported,
            beforeCount = nextBeforeCount,
        )
    }
}

private fun Long?.compareTaskRevision(existing: Long?): Int =
    when {
        existing == null && this == null -> 0
        existing == null -> 1
        this == null -> -1
        else -> compareTo(existing)
    }

private fun TaskSummary.withoutTaskProjectionRoute(): TaskSummary =
    copy(channelId = null, channelName = null, canClaim = true, readOnlyReason = null)

private fun TaskSummary.withTaskProjectionRoute(route: SharedTasksProjectionRoute?): TaskSummary =
    copy(
        channelId = route?.channelId,
        channelName = route?.channelName,
        canClaim = route?.canClaim ?: false,
        readOnlyReason = route?.readOnlyReason
    )

/**
 * Compares only revision-owned task data. Member presentation is enriched independently by each
 * Server and updatedAtLabel is a local rendering, so neither may turn one canonical revision into a
 * false conflict. Authorization remains projection-local via [SharedTasksProjectionRoute].
 */
private fun TaskSummary.hasSameCanonicalTaskFact(other: TaskSummary): Boolean =
    id == other.id &&
        title == other.title &&
        status == other.status &&
        taskNumber == other.taskNumber &&
        // A `detail=summary` row omits `conversationChannelId`, `conversationAnchored`, and
        // `hostMessageId` (`conversationDetailsLoaded == false`), so its compatibility `messageId`
        // differs from the full row's real `hostMessageId` (often null) at the same revision.
        ((messageId == other.messageId && parentMessageId == other.parentMessageId) ||
            !conversationDetailsLoaded ||
            !other.conversationDetailsLoaded) &&
        threadId == other.threadId &&
        isThreadTask == other.isThreadTask &&
        assignee.taskPrincipalIdentity() == other.assignee.taskPrincipalIdentity() &&
        creator.taskPrincipalIdentity() == other.creator.taskPrincipalIdentity() &&
        // A `detail=summary` row leaves the description out (descriptionLoaded false): that is not a
        // different description, so it never makes a conflict with the full fact of its revision.
        (description == other.description || !descriptionLoaded || !other.descriptionLoaded) &&
        revision == other.revision

private fun MemberProfile?.taskPrincipalIdentity(): Pair<MemberKind, String>? =
    this?.let { profile -> profile.kind to profile.id.value }

private fun Map<String, TaskSnapshot>.reprojectServerTask(
    fact: TaskSummary,
    routes: Map<SharedTasksTaskKey, SharedTasksProjectionRoute>
): Map<String, TaskSnapshot> =
    mapValues { (serverId, snapshot) ->
        if (snapshot.tasks.none { it.id == fact.id }) {
            snapshot
        } else {
            snapshot.upsert(fact.withTaskProjectionRoute(routes[SharedTasksTaskKey(serverId, fact.id)]))
        }
    }

private fun Map<SharedTasksChannelKey, TaskSnapshot>.reprojectChannelTask(
    fact: TaskSummary,
    routes: Map<SharedTasksTaskKey, SharedTasksProjectionRoute>
): Map<SharedTasksChannelKey, TaskSnapshot> =
    mapValues { (key, snapshot) ->
        if (snapshot.tasks.none { it.id == fact.id }) {
            snapshot
        } else {
            snapshot.upsert(fact.withTaskProjectionRoute(routes[SharedTasksTaskKey(key.serverId, fact.id)]))
        }
    }

private fun Map<String, TaskSnapshot>.reprojectServerTasksBatch(
    factsById: Map<TaskId, TaskSummary>,
    routes: Map<SharedTasksTaskKey, SharedTasksProjectionRoute>,
): Map<String, TaskSnapshot> =
    mapValues { (serverId, snapshot) ->
        snapshot.replaceFactsForServer(serverId, factsById, routes)
    }

private fun Map<SharedTasksChannelKey, TaskSnapshot>.reprojectChannelTasksBatch(
    factsById: Map<TaskId, TaskSummary>,
    routes: Map<SharedTasksTaskKey, SharedTasksProjectionRoute>,
): Map<SharedTasksChannelKey, TaskSnapshot> =
    mapValues { (key, snapshot) ->
        snapshot.replaceFactsForServer(key.serverId, factsById, routes)
    }

/** Single O(N) pass preserving [TaskSnapshot.summaryCounts] (reply counts never change task status). */
private fun TaskSnapshot.replaceFactsForServer(
    serverId: String,
    factsById: Map<TaskId, TaskSummary>,
    routes: Map<SharedTasksTaskKey, SharedTasksProjectionRoute>,
): TaskSnapshot {
    var changed = false
    val nextTasks =
        tasks.map { existing ->
            val updatedFact = factsById[existing.id] ?: return@map existing
            val route = routes[SharedTasksTaskKey(serverId, existing.id)] ?: return@map existing
            val projected = updatedFact.withTaskProjectionRoute(route)
            if (projected == existing) {
                existing
            } else {
                changed = true
                projected
            }
        }
    return if (changed) copy(tasks = nextTasks) else this
}

private fun <K> Map<K, TaskSnapshot>.removeTaskFromAll(taskId: TaskId): Map<K, TaskSnapshot> =
    mapValues { (_, snapshot) -> snapshot.remove(taskId) }

private fun SharedTasksDataStoreState.reconcileProjectionRoutes(
    serverId: String,
    scope: SharedTasksScope,
    taskIds: Set<TaskId>
): SharedTasksDataStoreState {
    val retainedRoutes =
        taskProjectionRoutes.filter { (key, route) ->
            when {
                key.serverId != serverId -> true
                key.taskId in taskIds -> true
                scope == SharedTasksScope.Server -> false
                scope is SharedTasksScope.Channel -> route.channelId != scope.channelId
                else -> true
            }
        }
    if (retainedRoutes.size == taskProjectionRoutes.size) return this
    val routedTaskIds = retainedRoutes.keys.mapTo(mutableSetOf()) { key -> key.taskId }
    return copy(
        taskProjectionRoutes = retainedRoutes,
        canonicalTaskFacts = canonicalTaskFacts.filterKeys { taskId -> taskId in routedTaskIds },
        canonicalConflicts = canonicalConflicts.filterTo(mutableSetOf()) { taskId -> taskId in routedTaskIds }
    )
}

private fun SharedTasksDataStoreState.projectTaskMutation(
    serverId: String,
    projectedTask: TaskSummary
): SharedTasksDataStoreState {
    val taskChannelId = projectedTask.channelId?.value.normalizedTasksStoreId()
    val taskChannelName = projectedTask.channelName.normalizedTasksChannelName()
    val nextProjectionRevision = projectionRevision + 1L
    val nextMutationRevision = mutationRevision + 1L
    val previousServerRevision = serverSnapshotRevisions[serverId] ?: 0L
    val serverSnapshot =
        (serverSnapshots[serverId] ?: TaskSnapshot(tasks = emptyList(), summaryCounts = emptyMap()))
            .upsert(projectedTask)
    val serverSnapshotStatus =
        serverSnapshotStatuses[serverId]
            ?: SharedTasksDataStoreStatus.Partial
    val taskChannelKey =
        when {
            taskChannelId != null ->
                SharedTasksChannelKey(serverId = serverId, channelId = taskChannelId)
            taskChannelName != null ->
                SharedTasksChannelKey(serverId = serverId, channelName = taskChannelName)
            else -> null
        }
    return copy(
        serverSnapshots = serverSnapshots + (serverId to serverSnapshot),
        serverSnapshotStatuses = serverSnapshotStatuses + (serverId to serverSnapshotStatus),
        serverSnapshotRevisions = serverSnapshotRevisions + (serverId to nextProjectionRevision),
        offlineChannelStandIns = offlineChannelStandIns.filterKeys { it.serverId != serverId },
        channelSnapshots =
            channelSnapshots
                .mapValues { (key, snapshot) ->
                    if (key.serverId != serverId) return@mapValues snapshot
                    val isTargetChannel =
                        (taskChannelId != null && key.channelId == taskChannelId) ||
                            (taskChannelName != null && key.channelName == taskChannelName)
                    when {
                        isTargetChannel -> snapshot.upsert(projectedTask)
                        snapshot.tasks.any { currentTask -> currentTask.id == projectedTask.id } ->
                            snapshot.remove(projectedTask.id)
                        else -> snapshot
                    }
                }
                .let { snapshots ->
                    if (
                        taskChannelKey == null ||
                        snapshots.containsKey(taskChannelKey) ||
                        serverSnapshotStatus == SharedTasksDataStoreStatus.Loaded
                    ) {
                        snapshots
                    } else {
                        snapshots + (
                            taskChannelKey to
                                TaskSnapshot(tasks = emptyList(), summaryCounts = emptyMap()).upsert(projectedTask)
                            )
                    }
                },
        channelSnapshotStatuses =
            channelSnapshotStatuses.let { statuses ->
                if (
                    taskChannelKey == null ||
                    statuses.containsKey(taskChannelKey) ||
                    serverSnapshotStatus == SharedTasksDataStoreStatus.Loaded
                ) {
                    statuses
                } else {
                    statuses + (taskChannelKey to serverSnapshotStatus)
                }
            },
        channelSnapshotRevisions =
            channelSnapshotRevisions
                .mapValues { (key, revision) ->
                    val isTargetChannel =
                        (taskChannelId != null && key.channelId == taskChannelId) ||
                            (taskChannelName != null && key.channelName == taskChannelName)
                    if (
                        key.serverId == serverId &&
                        (taskChannelId != null || isTargetChannel) &&
                        revision >= previousServerRevision
                    ) {
                        nextProjectionRevision
                    } else {
                        revision
                    }
                }
                .let { revisions ->
                    if (
                        taskChannelKey == null ||
                        revisions.containsKey(taskChannelKey) ||
                        serverSnapshotStatus == SharedTasksDataStoreStatus.Loaded
                    ) {
                        revisions
                    } else {
                        revisions + (taskChannelKey to nextProjectionRevision)
                    }
                },
        projectionRevision = nextProjectionRevision,
        mutationRevision = nextMutationRevision,
        taskMutations =
            taskMutations +
                (SharedTasksTaskKey(serverId, projectedTask.id) to
                    SharedTasksTaskMutation(nextMutationRevision, projectedTask))
    )
}

private fun SharedTasksDataStoreState.upsertTaskState(
    serverId: String,
    task: TaskSummary,
    supersedeStatusMutation: Boolean
): SharedTasksTaskUpsert {
    val key = SharedTasksTaskKey(serverId, task.id)
    val fold = foldCanonicalTask(serverId, task)
    var nextState = fold.state
    val projectedTask =
        if (supersedeStatusMutation && fold.outcome == SharedTaskFactFoldOutcome.StaleIgnored) {
            statusMutations[key]?.optimisticTask ?: fold.projectedTask
        } else {
            fold.projectedTask
        }
    if (projectedTask != null) {
        nextState = nextState.projectTaskMutation(serverId, projectedTask)
    }
    if (supersedeStatusMutation && fold.outcome != SharedTaskFactFoldOutcome.StaleIgnored) {
        nextState = nextState.copy(statusMutations = nextState.statusMutations - key)
    }
    return SharedTasksTaskUpsert(
        state = nextState,
        projectedTask = projectedTask,
        outcome = fold.outcome
    )
}

private fun SharedTasksDataStoreState.commitStatusMutationResponse(
    permit: SharedTasksStatusMutationPermit,
    task: TaskSummary
): SharedTasksTaskUpsert {
    val key = SharedTasksTaskKey(permit.serverId, permit.taskId)
    val route = taskProjectionRoutes[key]
        ?: return SharedTasksTaskUpsert(this, null, SharedTaskFactFoldOutcome.Conflict)
    val currentFact = canonicalTaskFacts[permit.taskId]
    val committedRevision =
        if (task.revision.compareTaskRevision(currentFact?.revision) < 0) {
            currentFact?.revision
        } else {
            task.revision
        }
    val committedFact =
        task.copy(revision = committedRevision).withoutTaskProjectionRoute().withViewerConversationFollow(task, currentFact)
    val canonicalState =
        copy(
            canonicalTaskFacts = canonicalTaskFacts + (permit.taskId to committedFact),
            canonicalConflicts = canonicalConflicts - permit.taskId,
            serverSnapshots = serverSnapshots.reprojectServerTask(committedFact, taskProjectionRoutes),
            channelSnapshots = channelSnapshots.reprojectChannelTask(committedFact, taskProjectionRoutes)
        )
    val projectedTask = committedFact.withTaskProjectionRoute(route)
    return SharedTasksTaskUpsert(
        state = canonicalState.projectTaskMutation(permit.serverId, projectedTask),
        projectedTask = projectedTask,
        outcome = SharedTaskFactFoldOutcome.Accepted
    )
}

private fun SharedTasksDataStoreState.statusMutationProjection(
    serverId: String,
    taskId: TaskId,
    expectedRevision: Long?
): TaskSummary? {
    if (taskId in canonicalConflicts) return null
    val key = SharedTasksTaskKey(serverId, taskId)
    val route = taskProjectionRoutes[key] ?: return null
    if (route.channelId == null) return null
    // Read-only projections (historical joint tasks on a participant) have no write target.
    if (route.readOnlyReason != null) return null
    val task =
        statusMutations[key]?.optimisticTask
            ?: canonicalTaskFacts[taskId]?.withTaskProjectionRoute(route)
            ?: return null
    if (task.revision != null && expectedRevision != task.revision) return null
    return task.withTaskProjectionRoute(route)
}

private fun SharedTasksDataStoreState.removeTaskState(
    serverId: String,
    taskId: TaskId
): SharedTasksDataStoreState {
    val nextProjectionRevision = projectionRevision + 1L
    val nextMutationRevision = mutationRevision + 1L
    val previousServerRevision = serverSnapshotRevisions[serverId] ?: 0L
    val removedTask =
        serverSnapshots[serverId]?.tasks?.firstOrNull { it.id == taskId }
            ?: channelSnapshots.entries.firstOrNull { (key, snapshot) ->
                key.serverId == serverId && snapshot.tasks.any { it.id == taskId }
            }?.value?.tasks?.firstOrNull { it.id == taskId }
            ?: canonicalTaskFacts[taskId]?.withTaskProjectionRoute(taskProjectionRoutes[SharedTasksTaskKey(serverId, taskId)])
    val cleanedServerSnapshots =
        serverSnapshots.removeTaskFromAll(taskId).let { map ->
            if (removedTask == null) map else map.stripRemovedDependencyOnServer(serverId, removedTask)
        }
    val cleanedChannelSnapshots =
        channelSnapshots.removeTaskFromAll(taskId).let { map ->
            if (removedTask == null) map else map.stripRemovedDependencyOnServerChannels(serverId, removedTask)
        }
    val cleanedCanonicalFacts =
        (canonicalTaskFacts - taskId).let { facts ->
            if (removedTask == null) {
                facts
            } else {
                facts.mapValues { (id, fact) ->
                    val route = taskProjectionRoutes[SharedTasksTaskKey(serverId, id)]
                    if (route?.channelId != null && route.channelId == removedTask.channelId) {
                        fact.withTaskProjectionRoute(route).withoutRemovedTaskDependency(removedTask).withoutTaskProjectionRoute()
                    } else {
                        fact
                    }
                }
            }
        }
    return copy(
        serverSnapshots = cleanedServerSnapshots,
        channelSnapshots = cleanedChannelSnapshots,
        offlineChannelStandIns = offlineChannelStandIns.removeTaskFromAll(taskId),
        serverSnapshotRevisions =
            serverSnapshotRevisions.let { revisions ->
                if (revisions.containsKey(serverId)) {
                    revisions + (serverId to nextProjectionRevision)
                } else {
                    revisions
                }
            },
        channelSnapshotRevisions =
            channelSnapshotRevisions.mapValues { (key, revision) ->
                if (key.serverId == serverId && revision >= previousServerRevision) {
                    nextProjectionRevision
                } else {
                    revision
                }
            },
        projectionRevision = nextProjectionRevision,
        mutationRevision = nextMutationRevision,
        taskMutations =
            taskMutations +
                (SharedTasksTaskKey(serverId, taskId) to
                    SharedTasksTaskMutation(nextMutationRevision, null)),
        statusMutations = statusMutations - SharedTasksTaskKey(serverId, taskId),
        canonicalTaskFacts = cleanedCanonicalFacts,
        taskProjectionRoutes = taskProjectionRoutes.filterKeys { key -> key.taskId != taskId },
        canonicalConflicts = canonicalConflicts - taskId
    )
}

private fun Map<String, TaskSnapshot>.stripRemovedDependencyOnServer(
    serverId: String,
    removed: TaskSummary,
): Map<String, TaskSnapshot> {
    val snapshot = this[serverId] ?: return this
    val cleaned = snapshot.stripRemovedDependency(removed)
    return if (cleaned === snapshot) this else this + (serverId to cleaned)
}

private fun Map<SharedTasksChannelKey, TaskSnapshot>.stripRemovedDependencyOnServerChannels(
    serverId: String,
    removed: TaskSummary,
): Map<SharedTasksChannelKey, TaskSnapshot> =
    mapValues { (key, snapshot) ->
        if (key.serverId != serverId) snapshot else snapshot.stripRemovedDependency(removed)
    }

private fun TaskSnapshot.stripRemovedDependency(removed: TaskSummary): TaskSnapshot {
    var changed = false
    val nextTasks =
        tasks.map { task ->
            val updated = task.withoutRemovedTaskDependency(removed)
            if (updated !== task) changed = true
            updated
        }
    return if (changed) copy(tasks = nextTasks) else this
}

/**
 * Channel-scoped delete (`SyncTaskDelete` from `/api/sync/changes`, slock #14975): removes [taskId]
 * from [channelId] on [serverId] without touching other channels (e.g. when the task moved to
 * another channel and its new-channel upsert already landed) or other servers.
 */
private fun SharedTasksDataStoreState.removeTaskFromChannelState(
    serverId: String,
    channelId: String,
    taskId: TaskId,
): SharedTasksDataStoreState {
    val normalizedChannelId = channelId.normalizedTasksStoreId() ?: return this
    val nextProjectionRevision = projectionRevision + 1L
    val nextMutationRevision = mutationRevision + 1L
    val previousServerRevision = serverSnapshotRevisions[serverId] ?: 0L
    val routeKey = SharedTasksTaskKey(serverId, taskId)
    val existingRoute = taskProjectionRoutes[routeKey]
    val existingRouteChannelId = existingRoute?.channelId?.value.normalizedTasksStoreId()
    val routeBelongsToOtherChannel = existingRouteChannelId != null && existingRouteChannelId != normalizedChannelId
    val nextChannelSnapshots =
        channelSnapshots.mapValues { (key, snapshot) ->
            when {
                key.serverId != serverId -> snapshot
                key.channelId == normalizedChannelId -> snapshot.remove(taskId)
                key.channelId == null &&
                    snapshot.tasks.any { it.id == taskId && it.channelId?.value.normalizedTasksStoreId() == normalizedChannelId } ->
                    snapshot.remove(taskId)
                else -> snapshot
            }
        }
    val nextServerSnapshots =
        serverSnapshots[serverId]?.let { snapshot ->
            val existingTask = snapshot.tasks.firstOrNull { it.id == taskId }
            val existingTaskChannelId = existingTask?.channelId?.value.normalizedTasksStoreId()
            val shouldRemoveFromServer =
                existingTask != null &&
                    (existingTaskChannelId == normalizedChannelId || (existingTaskChannelId == null && !routeBelongsToOtherChannel))
            if (shouldRemoveFromServer) {
                serverSnapshots + (serverId to snapshot.remove(taskId))
            } else {
                serverSnapshots
            }
        } ?: serverSnapshots
    val nextTaskProjectionRoutes =
        if (!routeBelongsToOtherChannel && existingRoute != null) {
            taskProjectionRoutes - routeKey
        } else {
            taskProjectionRoutes
        }
    val taskStillRouted = nextTaskProjectionRoutes.keys.any { key -> key.taskId == taskId }
    val nextCanonicalTaskFacts = if (taskStillRouted) canonicalTaskFacts else canonicalTaskFacts - taskId
    val nextCanonicalConflicts = if (taskStillRouted) canonicalConflicts else canonicalConflicts - taskId
    val nextStatusMutations =
        if (statusMutations[routeKey]?.channelId?.value.normalizedTasksStoreId() == normalizedChannelId) {
            statusMutations - routeKey
        } else {
            statusMutations
        }
    val nextTaskMutations =
        if (routeBelongsToOtherChannel) {
            taskMutations
        } else {
            taskMutations +
                (routeKey to SharedTasksTaskMutation(nextMutationRevision, task = null, deletedChannelId = normalizedChannelId))
        }
    val nextServerSnapshotRevisions =
        if (serverSnapshotRevisions.containsKey(serverId)) {
            serverSnapshotRevisions + (serverId to nextProjectionRevision)
        } else {
            serverSnapshotRevisions
        }
    val nextChannelSnapshotRevisions =
        channelSnapshotRevisions.mapValues { (key, revision) ->
            if (key.serverId == serverId && revision >= previousServerRevision) {
                nextProjectionRevision
            } else {
                revision
            }
        }
    val nextOfflineChannelStandIns =
        offlineChannelStandIns.mapValues { (key, snapshot) ->
            when {
                key.serverId != serverId -> snapshot
                key.channelId == normalizedChannelId -> snapshot.remove(taskId)
                else -> snapshot
            }
        }
    return copy(
        serverSnapshots = nextServerSnapshots,
        channelSnapshots = nextChannelSnapshots,
        offlineChannelStandIns = nextOfflineChannelStandIns,
        serverSnapshotRevisions = nextServerSnapshotRevisions,
        channelSnapshotRevisions = nextChannelSnapshotRevisions,
        projectionRevision = nextProjectionRevision,
        mutationRevision = nextMutationRevision,
        taskMutations = nextTaskMutations,
        statusMutations = nextStatusMutations,
        canonicalTaskFacts = nextCanonicalTaskFacts,
        taskProjectionRoutes = nextTaskProjectionRoutes,
        canonicalConflicts = nextCanonicalConflicts,
    )
}

private const val CountedReplyKeyLimit = 512

private data class ExactChannelSnapshotFreshness(
    val ownerIdentity: String?,
    val mark: TimeMark,
)

@RaftCoreInternalApi class SharedTasksDataStore(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    private val ownerIdentityProvider: (suspend () -> String?)? = null,
    private val currentServerIdProvider: (suspend () -> String?)? = null,
    /**
     * Offline-first (artin: everything fetched is stored locally): every loaded list (the server board, each
     * channel's list) is stored once it holds only confirmed facts, and read back as a Tasks list's stand-in
     * on a cold or offline open. Null: memory only.
     */
    @RaftCoreInternalApi val offlineLists: SharedTasksOfflineLists? = null,
    /** At most one mirror pass per this period (a burst of realtime frames is one write per list). */
    private val offlineWritePeriodMillis: Long = 1_000L,
    private val offlineLogger: (String) -> Unit = {},
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val channelEntityStore: SharedChannelEntityStore? = null,
) {
    private val state = MutableStateFlow(SharedTasksDataStoreState())
    private val freshnessLock = SynchronizedObject()
    private val exactChannelSnapshotMarks = mutableMapOf<SharedTasksChannelKey, ExactChannelSnapshotFreshness>()
    private var channelEntityObserveJob: Job? = null

    // The mirror's bookkeeping, guarded by [offlineLock]:
    // - the hash of each list as last stored (not the list: memory stays small);
    // - lists the server took away (lost permission) and servers lost (dropServer): not mirrored until a
    //   fresh answer for that list is published again (a load started after the drop).
    private val offlineLock = SynchronizedObject()
    private val persistedHashes = mutableMapOf<Pair<String, String>, Int>()
    private val offlineBlockedLists = mutableSetOf<Pair<String, String>>()
    private val offlineBlockedServers = mutableSetOf<String>()
    private val offlineReopenedLists = mutableSetOf<Pair<String, String>>()

    private fun offlineBlocked(serverId: String, listId: String): Boolean =
        synchronized(offlineLock) {
            val key = serverId to listId
            key in offlineBlockedLists || (serverId in offlineBlockedServers && key !in offlineReopenedLists)
        }

    /** A fresh answer for the list was published: the mirror may store it again. */
    private fun reopenOfflineList(serverId: String, scope: SharedTasksScope) {
        val key = serverId to scope.offlineListId()
        synchronized(offlineLock) {
            offlineBlockedLists -= key
            if (serverId in offlineBlockedServers) offlineReopenedLists += key
        }
    }

    init {
        if (offlineLists != null) scope.launch { persistLoadedLists(offlineLists) }
        val entityStore = channelEntityStore
        if (entityStore != null) {
            channelEntityObserveJob =
                scope.launch {
                    entityStore.state.collect { entityState ->
                        applyCanonicalChannelEntities(entityState)
                    }
                }
        }
    }

    /**
     * Mirrors the loaded lists to [lists]: after a load, a confirmed mutation, a realtime create / update /
     * delete. A server with a mutation still in flight waits (only confirmed facts are stored); a server not
     * loaded as a whole (Partial) is not stored.
     */
    private suspend fun persistLoadedLists(lists: SharedTasksOfflineLists) {
        var persistedOwner: TasksOfflineOwner? = null
        state.collect {
            try {
                // The instant first, then the state: a wipe after this instant wins over what is read now.
                val observedAt = lists.now()
                val current = state.value
                val owner = TasksOfflineOwner.fromOwnerIdentity(current.ownerIdentity)
                if (owner != persistedOwner) {
                    synchronized(offlineLock) { persistedHashes.clear() }
                    persistedOwner = owner
                }
                if (owner != null) persistLoadedListsOnce(lists, current, owner, observedAt)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                offlineLogger("tasks_offline_mirror result=failure type=${error::class.simpleName}")
            }
            if (offlineWritePeriodMillis > 0) delay(offlineWritePeriodMillis)
        }
    }

    private suspend fun persistLoadedListsOnce(
        lists: SharedTasksOfflineLists,
        current: SharedTasksDataStoreState,
        owner: TasksOfflineOwner,
        observedAt: Long,
    ) {
        run {
            val pendingServers = current.statusMutations.keys.mapTo(mutableSetOf()) { it.serverId }
            val loaded =
                current.serverSnapshotStatuses
                    .filter { (serverId, status) -> status == SharedTasksDataStoreStatus.Loaded && serverId !in pendingServers }
                    .keys
                    .map { serverId -> Triple(serverId, SharedTasksScope.Server as SharedTasksScope, current.selectServerProjection(serverId)) } +
                    current.channelSnapshotStatuses
                        .filter { (key, status) ->
                            status == SharedTasksDataStoreStatus.Loaded && key.serverId !in pendingServers && key.channelId != null
                        }
                        .keys
                        .map { key ->
                            Triple(
                                key.serverId,
                                SharedTasksScope.Channel(ChannelId(key.channelId!!)) as SharedTasksScope,
                                current.selectChannelProjection(key.serverId, key.channelId, null),
                            )
                        }
            for ((serverId, listScope, slice) in loaded) {
                if (slice.status != SharedTasksDataStoreStatus.Loaded || slice.needsCanonicalRefetch) continue
                val listKey = serverId to listScope.offlineListId()
                if (offlineBlocked(serverId, listKey.second)) continue
                val stored = slice.tasks.toStoredFirstPage()
                val hash = stored.hashCode()
                if (synchronized(offlineLock) { persistedHashes[listKey] } == hash) continue
                if (stored.isEmpty()) {
                    // An empty list is no stand-in (the Empty state is): the stored copy goes.
                    lists.remove(owner, serverId, listScope)
                } else {
                    lists.write(owner, serverId, listScope, stored, observedAt)
                }
                synchronized(offlineLock) { persistedHashes[listKey] = hash }
            }
        }
    }

    /**
     * Lost access to [serverId]: its lists leave memory (call before the offline resources are wiped, so the
     * mirror cannot store them again).
     */
    suspend fun dropServer(serverId: String) {
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return
        loadMutex.withLock {
            synchronized(offlineLock) {
                offlineBlockedServers += normalizedServerId
                offlineReopenedLists.removeAll { it.first == normalizedServerId }
                persistedHashes.keys.removeAll { it.first == normalizedServerId }
            }
            // A load already running for that server can no longer commit (its job is not current).
            loadsInFlight.keys.filter { it.serverId == normalizedServerId }.forEach(loadsInFlight::remove)
            synchronized(freshnessLock) {
                exactChannelSnapshotMarks.keys.removeAll { it.serverId == normalizedServerId }
            }
            dropServerLocked(normalizedServerId)
        }
    }

    /**
     * The server refused this list (lost permission): it leaves memory and the mirror forgets it, so a later
     * realtime patch cannot store it again; a fresh answer for it (published) re-opens it.
     */
    suspend fun dropList(serverId: String, scope: SharedTasksScope) {
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return
        val listKey = normalizedServerId to scope.offlineListId()
        loadMutex.withLock {
            synchronized(offlineLock) {
                offlineBlockedLists += listKey
                offlineReopenedLists -= listKey
                persistedHashes -= listKey
            }
            if (scope is SharedTasksScope.Channel) {
                scope.channelId.value.normalizedTasksStoreId()?.let { channelId ->
                    synchronized(freshnessLock) {
                        exactChannelSnapshotMarks.remove(SharedTasksChannelKey(normalizedServerId, channelId))
                    }
                }
            }
            state.update { current ->
                when (scope) {
                    SharedTasksScope.Server ->
                        current.copy(
                            serverSnapshots = current.serverSnapshots - normalizedServerId,
                            serverSnapshotStatuses = current.serverSnapshotStatuses - normalizedServerId,
                            offlineChannelStandIns = current.offlineChannelStandIns.filterKeys { it.serverId != normalizedServerId },
                        )
                    is SharedTasksScope.Channel -> {
                        val channelId = scope.channelId.value.normalizedTasksStoreId()
                        val keep: (SharedTasksChannelKey) -> Boolean = { !(it.serverId == normalizedServerId && it.channelId == channelId) }
                        current.copy(
                            channelSnapshots = current.channelSnapshots.filterKeys(keep),
                            channelSnapshotStatuses = current.channelSnapshotStatuses.filterKeys(keep),
                            offlineChannelStandIns = current.offlineChannelStandIns.filterKeys(keep),
                        )
                    }
                }
            }
        }
    }

    private fun dropServerLocked(normalizedServerId: String) {
        state.update { current ->
            current.copy(
                serverSnapshots = current.serverSnapshots - normalizedServerId,
                serverSnapshotStatuses = current.serverSnapshotStatuses - normalizedServerId,
                serverSnapshotRevisions = current.serverSnapshotRevisions - normalizedServerId,
                authoritativeServerSnapshotRevisions = current.authoritativeServerSnapshotRevisions - normalizedServerId,
                channelSnapshots = current.channelSnapshots.filterKeys { it.serverId != normalizedServerId },
                channelSnapshotStatuses = current.channelSnapshotStatuses.filterKeys { it.serverId != normalizedServerId },
                channelSnapshotRevisions = current.channelSnapshotRevisions.filterKeys { it.serverId != normalizedServerId },
                channelLiveRefreshCounts = current.channelLiveRefreshCounts.filterKeys { it.serverId != normalizedServerId },
                offlineChannelStandIns = current.offlineChannelStandIns.filterKeys { it.serverId != normalizedServerId },
                taskMutations = current.taskMutations.filterKeys { it.serverId != normalizedServerId },
                statusMutations = current.statusMutations.filterKeys { it.serverId != normalizedServerId },
                taskProjectionRoutes = current.taskProjectionRoutes.filterKeys { it.serverId != normalizedServerId },
            )
        }
    }
    private val loadMutex = Mutex()
    private val loadsInFlight =
        mutableMapOf<SharedTasksSnapshotLoadKey, Deferred<DataResult<TaskSnapshot>>>()
    private var ownerIdentityBound = false
    private var ownerIdentity: String? = null
    private var ownerGeneration: Long = 0L

    suspend fun bindCurrentOwnerIdentity() {
        val identityProvider = ownerIdentityProvider ?: return
        loadMutex.withLock {
            // Read under the same lock that installs the binding. Otherwise an
            // older A read can pause, B can bind, then A can resume and rebind
            // stale identity over B.
            val nextIdentity = identityProvider()
            if (ownerIdentityBound && ownerIdentity == nextIdentity) return@withLock
            clearOwnerDataLocked()
            ownerIdentity = nextIdentity
            ownerIdentityBound = true
            state.value =
                state.value.copy(
                    ownerIdentityBound = true,
                    ownerIdentity = nextIdentity
                )
        }
    }

    /**
     * The owner identity the store is currently bound to (server + API base +
     * principal, per [ownerIdentityProvider]), or null when unbound. LoadMore
     * fences a page request against this so a page fetched for one owner is
     * never folded into a different owner's freshly cleared store (task #345).
     */
    suspend fun currentOwnerIdentity(): String? {
        bindCurrentOwnerIdentity()
        return ownerIdentity
    }

    /**
     * Capture the owner identity together with the current owner generation so a
     * request can be fenced against BOTH. Prefer this over [currentOwnerIdentity]
     * for any request that may outlive a logout/login of the same principal.
     */
    suspend fun currentOwnerSnapshot(): SharedTasksOwnerSnapshot {
        bindCurrentOwnerIdentity()
        return loadMutex.withLock {
            SharedTasksOwnerSnapshot(identity = ownerIdentity, generation = ownerGeneration)
        }
    }

    suspend fun clearOwnerData() {
        loadMutex.withLock {
            clearOwnerDataLocked()
            ownerIdentity = null
            ownerIdentityBound = false
        }
    }

    private fun clearOwnerDataLocked() {
        ownerGeneration += 1L
        loadsInFlight.values.forEach { it.cancel() }
        loadsInFlight.clear()
        synchronized(freshnessLock) { exactChannelSnapshotMarks.clear() }
        state.value = SharedTasksDataStoreState()
    }

    fun publishSnapshot(
        serverId: String,
        scope: SharedTasksScope,
        snapshot: TaskSnapshot,
        requestRevision: Long? = null,
        requestServerSnapshotRevision: Long? = null
    ): TaskSnapshot? {
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return null
        val effectiveSnapshot =
            channelEntityStore?.state?.value?.let { entityState ->
                snapshot.withCanonicalChannelEntities(normalizedServerId, entityState)
            } ?: snapshot
        reopenOfflineList(normalizedServerId, scope)
        var committedSnapshot: TaskSnapshot? = null
        state.update { current ->
            var base =
                current.reconcileProjectionRoutes(
                    serverId = normalizedServerId,
                    scope = scope,
                    taskIds = effectiveSnapshot.tasks.mapTo(mutableSetOf()) { task -> task.id }
                )
            val canonicalTasks =
                effectiveSnapshot.tasks.mapNotNull { task ->
                    val fold = base.foldCanonicalTask(normalizedServerId, task, authoritativeRefresh = true)
                    val mutationKey = SharedTasksTaskKey(normalizedServerId, task.id)
                    val activeMutation = fold.state.statusMutations[mutationKey]
                    val authoritativeResponseSupersedesMutation =
                        activeMutation != null &&
                            fold.outcome != SharedTaskFactFoldOutcome.StaleIgnored &&
                            (requestRevision == null || activeMutation.mutationRevision <= requestRevision)
                    base =
                        if (authoritativeResponseSupersedesMutation) {
                            fold.state.copy(statusMutations = fold.state.statusMutations - mutationKey)
                        } else {
                            fold.state
                        }
                    fold.projectedTask
                }
            val canonicalSnapshot =
                effectiveSnapshot.copy(
                    tasks = canonicalTasks,
                    summaryCounts = canonicalTasks.summaryCounts()
                )
            val nextProjectionRevision = base.projectionRevision + 1L
            val mergedSnapshot =
                if (requestRevision == null) {
                    canonicalSnapshot
                } else {
                    base.mergeTaskMutationsAfter(
                        serverId = normalizedServerId,
                        scope = scope,
                        snapshot = canonicalSnapshot,
                        requestRevision = requestRevision
                    )
                }
            when (scope) {
                SharedTasksScope.Server -> {
                    // Pre-warm the lookup index on the publishing/loader thread before exposing the
                    // snapshot to UI collectors so channel switches never build it on the main thread.
                    mergedSnapshot.projectionIndex
                    committedSnapshot = mergedSnapshot
                    base.copy(
                        serverSnapshots = base.serverSnapshots + (normalizedServerId to mergedSnapshot),
                        serverSnapshotStatuses =
                            base.serverSnapshotStatuses +
                                (normalizedServerId to SharedTasksDataStoreStatus.Loaded),
                        serverSnapshotRevisions =
                            base.serverSnapshotRevisions + (normalizedServerId to nextProjectionRevision),
                        authoritativeServerSnapshotRevisions =
                            base.authoritativeServerSnapshotRevisions +
                                (normalizedServerId to nextProjectionRevision),
                        offlineChannelStandIns =
                            base.offlineChannelStandIns.filterKeys { it.serverId != normalizedServerId },
                        projectionRevision = nextProjectionRevision
                    )
                }
                is SharedTasksScope.Channel -> {
                    val channelKey =
                        SharedTasksChannelKey(
                            serverId = normalizedServerId,
                            channelId = scope.channelId.value.normalizedTasksStoreId()
                        )
                    val hasNewerAuthoritativeServerSnapshot =
                        requestServerSnapshotRevision != null &&
                            (base.authoritativeServerSnapshotRevisions[normalizedServerId] ?: 0L) >
                                requestServerSnapshotRevision &&
                            base.serverSnapshotStatuses[normalizedServerId] == SharedTasksDataStoreStatus.Loaded
                    val snapshotToCommit =
                        if (hasNewerAuthoritativeServerSnapshot) {
                            base.serverSnapshots[normalizedServerId]
                                ?.forChannel(scope.channelId)
                                ?: mergedSnapshot
                        } else {
                            mergedSnapshot
                        }
                    val hasUnroutableMutationAfterRequest =
                        requestRevision?.let { revision ->
                            base.hasUnroutableTaskMutationAfter(normalizedServerId, revision)
                        } == true
                    val channelSnapshotRevision =
                        if (hasUnroutableMutationAfterRequest) {
                            requestServerSnapshotRevision ?: 0L
                        } else {
                            nextProjectionRevision
                        }
                    val originalServerSnapshot = current.serverSnapshots[normalizedServerId]
                    val originalServerStatus = current.serverSnapshotStatuses[normalizedServerId]
                    val serverSnapshot =
                        (base.serverSnapshots[normalizedServerId]
                            ?: TaskSnapshot(tasks = emptyList(), summaryCounts = emptyMap()))
                            .replaceChannel(scope.channelId, snapshotToCommit)
                    val serverSnapshotStatus =
                        base.serverSnapshotStatuses[normalizedServerId]
                            ?: SharedTasksDataStoreStatus.Partial
                    val serverSnapshotUnchanged =
                        originalServerSnapshot != null &&
                            serverSnapshot === originalServerSnapshot &&
                            serverSnapshotStatus == originalServerStatus
                    // Exact channel responses feed every task surface. Do not promote a response
                    // whose request predates a mutation that cannot be attributed to this channel,
                    // and do not re-emit or bump server revision when the channel's tasks match
                    // what the server snapshot already holds (avoids fanning out 3k-task server
                    // updates mid-navigation when opening a channel/thread).
                    val skipServerUpdate = hasUnroutableMutationAfterRequest || serverSnapshotUnchanged
                    snapshotToCommit.projectionIndex
                    if (!skipServerUpdate) {
                        serverSnapshot.projectionIndex
                    }
                    val reconciledServerSnapshots =
                        if (skipServerUpdate) {
                            base.serverSnapshots
                        } else {
                            base.serverSnapshots + (normalizedServerId to serverSnapshot)
                        }
                    val reconciledServerSnapshotStatuses =
                        if (skipServerUpdate) {
                            base.serverSnapshotStatuses
                        } else {
                            base.serverSnapshotStatuses + (normalizedServerId to serverSnapshotStatus)
                        }
                    val reconciledServerSnapshotRevisions =
                        if (skipServerUpdate) {
                            base.serverSnapshotRevisions
                        } else {
                            base.serverSnapshotRevisions + (normalizedServerId to nextProjectionRevision)
                        }
                    committedSnapshot = snapshotToCommit
                    base.copy(
                        serverSnapshots = reconciledServerSnapshots,
                        serverSnapshotStatuses = reconciledServerSnapshotStatuses,
                        serverSnapshotRevisions = reconciledServerSnapshotRevisions,
                        channelSnapshots =
                            base.channelSnapshots +
                                (channelKey to snapshotToCommit),
                        channelSnapshotStatuses =
                            base.channelSnapshotStatuses +
                                (channelKey to SharedTasksDataStoreStatus.Loaded),
                        channelSnapshotRevisions =
                            base.channelSnapshotRevisions + (channelKey to channelSnapshotRevision),
                        channelLiveRefreshCounts =
                            base.channelLiveRefreshCounts +
                                (channelKey to ((base.channelLiveRefreshCounts[channelKey] ?: 1L) + 1L)),
                        offlineChannelStandIns = base.offlineChannelStandIns - channelKey,
                        projectionRevision = nextProjectionRevision
                    )
                }
            }
        }
        return committedSnapshot
    }

    suspend fun loadSnapshot(
        serverId: String,
        scope: SharedTasksScope,
        forceRefresh: Boolean = false,
        fetch: suspend () -> DataResult<TaskSnapshot>
    ): DataResult<TaskSnapshot> {
        bindCurrentOwnerIdentity()
        val normalizedServerId = serverId.normalizedTasksStoreId()
            ?: return DataResult.Error(ScreenError(code = "selected_server_missing", retryable = false))
        if (!forceRefresh) {
            projection(normalizedServerId, scope).loadedSnapshotOrNull()?.let { return DataResult.Content(it) }
        }
        val key = SharedTasksSnapshotLoadKey(normalizedServerId, scope)
        var created: Deferred<DataResult<TaskSnapshot>>? = null
        var immediate: TaskSnapshot? = null
        val deferred =
            loadMutex.withLock {
                loadsInFlight[key]
                    ?: if (!forceRefresh) {
                        projection(normalizedServerId, scope).loadedSnapshotOrNull()?.let { snapshot ->
                            immediate = snapshot
                            null
                        } ?: createSnapshotLoad(key, fetch).also { candidate ->
                            loadsInFlight[key] = candidate
                            created = candidate
                        }
                    } else {
                        createSnapshotLoad(key, fetch).also { candidate ->
                            loadsInFlight[key] = candidate
                            created = candidate
                        }
                    }
            }
        immediate?.let { return DataResult.Content(it) }
        val shared = deferred ?: error("shared tasks snapshot load missing")
        created?.start()
        return shared.await()
    }

    private fun createSnapshotLoad(
        key: SharedTasksSnapshotLoadKey,
        fetch: suspend () -> DataResult<TaskSnapshot>
    ): Deferred<DataResult<TaskSnapshot>> {
        val requestRevision = state.value.mutationRevision
        val requestServerSnapshotRevision =
            state.value.authoritativeServerSnapshotRevisions[key.serverId] ?: 0L
        val requestOwnerGeneration = ownerGeneration
        return scope.async(start = CoroutineStart.LAZY) {
            try {
                val result = fetch()
                val currentJob = coroutineContext[Job]
                loadMutex.withLock {
                    if (
                        ownerGeneration != requestOwnerGeneration ||
                        loadsInFlight[key] !== currentJob
                    ) {
                        return@withLock result
                    }
                    when (result) {
                        is DataResult.Content -> {
                            val committed =
                                publishSnapshot(
                                    key.serverId,
                                    key.scope,
                                    result.data,
                                    requestRevision,
                                    requestServerSnapshotRevision
                                )
                                    ?: return@withLock result
                            recordExactChannelSnapshotFresh(key.serverId, key.scope)
                            if (committed.tasks.isEmpty()) {
                                DataResult.Empty(EmptyReason.NoTasks)
                            } else {
                                DataResult.Content(committed)
                            }
                        }
                        is DataResult.Empty -> {
                            val committed =
                                publishSnapshot(
                                    key.serverId,
                                    key.scope,
                                    TaskSnapshot(tasks = emptyList(), summaryCounts = emptyMap()),
                                    requestRevision,
                                    requestServerSnapshotRevision
                                ) ?: return@withLock result
                            recordExactChannelSnapshotFresh(key.serverId, key.scope)
                            if (committed.tasks.isEmpty()) result else DataResult.Content(committed)
                        }
                        is DataResult.Error -> result
                        is DataResult.NoPermission -> result
                    }
                }
            } finally {
                val currentJob = coroutineContext[Job]
                loadMutex.withLock {
                    if (loadsInFlight[key] === currentJob) {
                        loadsInFlight.remove(key)
                    }
                }
            }
        }
    }

    /**
     * Synchronous fixture seam for stores without an owner provider. Production stores fail closed
     * and must use one of the suspend owner-bound upsert methods below.
     */
    fun upsertTask(serverId: String, task: TaskSummary): SharedTaskFactFoldOutcome {
        if (ownerIdentityProvider != null) return SharedTaskFactFoldOutcome.Conflict
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return SharedTaskFactFoldOutcome.Conflict
        val overlaidTask =
            channelEntityStore?.state?.value?.let { entityState ->
                task.withCanonicalChannelEntity(normalizedServerId, entityState)
            } ?: task
        var outcome = SharedTaskFactFoldOutcome.Accepted
        state.update { current ->
            val upsert = current.upsertTaskState(normalizedServerId, overlaidTask, supersedeStatusMutation = true)
            outcome = upsert.outcome
            upsert.state
        }
        return outcome
    }

    suspend fun upsertTaskForCurrentOwner(
        serverId: String,
        task: TaskSummary
    ): SharedTaskFactFoldOutcome? =
        upsertTaskForCurrentOwnerWithPrevious(serverId, task)?.first

    /**
     * Atomically captures the prior non-conflicted canonical fact (if any) before folding [task].
     * Used by `task_waiting_on_you_v0` (`task:updated`) to distinguish a new waiting hold from a
     * status/field update under the same hold (`claimedAt` unchanged).
     */
    @RaftCoreInternalApi suspend fun upsertTaskForCurrentOwnerWithPrevious(
        serverId: String,
        task: TaskSummary
    ): Pair<SharedTaskFactFoldOutcome, TaskSummary?>? {
        bindCurrentOwnerIdentity()
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return null
        val overlaidTask =
            channelEntityStore?.state?.value?.let { entityState ->
                task.withCanonicalChannelEntity(normalizedServerId, entityState)
            } ?: task
        return loadMutex.withLock {
            val current = state.value
            val previous = if (overlaidTask.id in current.canonicalConflicts) null else current.canonicalTaskFacts[overlaidTask.id]
            val upsert = current.upsertTaskState(normalizedServerId, overlaidTask, supersedeStatusMutation = true)
            state.value = upsert.state
            upsert.outcome to previous
        }
    }

    /**
     * [upsertTaskForCurrentServer] for a page of rows, folded in order and published once (one
     * projection emission per page, not one per row). Null when [serverId] is no longer current.
     */
    suspend fun upsertTasksForCurrentServer(
        serverId: String,
        tasks: List<TaskSummary>
    ): List<SharedTaskFactFoldOutcome>? {
        if (tasks.isEmpty()) return emptyList()
        bindCurrentOwnerIdentity()
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return null
        val entityState = channelEntityStore?.state?.value
        return loadMutex.withLock {
            if (!isCurrentServerLocked(normalizedServerId)) return@withLock null
            var next = state.value
            val outcomes =
                tasks.map { rawTask ->
                    val task = entityState?.let { rawTask.withCanonicalChannelEntity(normalizedServerId, it) } ?: rawTask
                    val upsert = next.upsertTaskState(normalizedServerId, task, supersedeStatusMutation = true)
                    next = upsert.state
                    upsert.outcome
                }
            next.serverSnapshots[normalizedServerId]?.projectionIndex
            state.value = next
            outcomes
        }
    }

    suspend fun upsertTaskForCurrentServer(
        serverId: String,
        task: TaskSummary
    ): SharedTaskFactFoldOutcome? {
        bindCurrentOwnerIdentity()
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return null
        val overlaidTask =
            channelEntityStore?.state?.value?.let { entityState ->
                task.withCanonicalChannelEntity(normalizedServerId, entityState)
            } ?: task
        return loadMutex.withLock {
            if (!isCurrentServerLocked(normalizedServerId)) return@withLock null
            val upsert = state.value.upsertTaskState(normalizedServerId, overlaidTask, supersedeStatusMutation = true)
            state.value = upsert.state
            upsert.outcome
        }
    }

    suspend fun beginStatusMutation(
        serverId: String,
        scope: SharedTasksScope,
        taskId: TaskId,
        expectedRevision: Long?,
        status: TaskStatus
    ): SharedTasksStatusMutationPermit? {
        bindCurrentOwnerIdentity()
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return null
        return loadMutex.withLock {
            if (!isCurrentServerLocked(normalizedServerId)) return@withLock null
            val current = state.value
            val previousTask =
                current.statusMutationProjection(normalizedServerId, taskId, expectedRevision)
                    ?: return@withLock null
            val channelId = previousTask.channelId ?: return@withLock null
            if (scope is SharedTasksScope.Channel && scope.channelId != channelId) return@withLock null
            val optimisticTask = previousTask.copy(status = status)
            beginTaskMutationLocked(current, normalizedServerId, channelId, taskId, previousTask, optimisticTask)
        }
    }

    /**
     * Assign/unassign twin of [beginStatusMutation]: snapshots the projected task
     * and projects the optimistic assignee copy. Shares the same one-pending-
     * mutation-per-task invariant (same permit table), so an in-flight status
     * write blocks an assign on the same task and vice versa.
     */
    suspend fun beginAssignMutation(
        serverId: String,
        scope: SharedTasksScope,
        taskId: TaskId,
        expectedRevision: Long?,
        assignee: MemberProfile?
    ): SharedTasksStatusMutationPermit? {
        bindCurrentOwnerIdentity()
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return null
        return loadMutex.withLock {
            if (!isCurrentServerLocked(normalizedServerId)) return@withLock null
            val current = state.value
            val previousTask =
                current.statusMutationProjection(normalizedServerId, taskId, expectedRevision)
                    ?: return@withLock null
            val channelId = previousTask.channelId ?: return@withLock null
            if (scope is SharedTasksScope.Channel && scope.channelId != channelId) return@withLock null
            val optimisticTask = previousTask.copy(assignee = assignee)
            beginTaskMutationLocked(current, normalizedServerId, channelId, taskId, previousTask, optimisticTask)
        }
    }

    /** Permit-table insert shared by every task mutation kind. Caller holds [loadMutex]. */
    private fun beginTaskMutationLocked(
        current: SharedTasksDataStoreState,
        normalizedServerId: String,
        channelId: ChannelId,
        taskId: TaskId,
        previousTask: TaskSummary,
        optimisticTask: TaskSummary
    ): SharedTasksStatusMutationPermit {
        val projected = current.projectTaskMutation(normalizedServerId, optimisticTask)
        val permit =
            SharedTasksStatusMutationPermit(
                id = current.nextStatusMutationId + 1L,
                ownerIdentity = ownerIdentity,
                ownerGeneration = ownerGeneration,
                serverId = normalizedServerId,
                channelId = channelId,
                taskId = taskId,
                previousTask = previousTask,
                optimisticTask = optimisticTask,
                mutationRevision = projected.mutationRevision
            )
        state.value =
            projected.copy(
                nextStatusMutationId = permit.id,
                statusMutations = projected.statusMutations + (SharedTasksTaskKey(normalizedServerId, taskId) to permit)
            )
        return permit
    }

    suspend fun completeStatusMutation(
        permit: SharedTasksStatusMutationPermit,
        task: TaskSummary
    ): TaskSummary? {
        bindCurrentOwnerIdentity()
        return loadMutex.withLock {
            if (task.id != permit.taskId || !isStatusMutationCurrentLocked(permit)) return@withLock null
            val key = SharedTasksTaskKey(permit.serverId, permit.taskId)
            val upsert = state.value.commitStatusMutationResponse(permit, task)
            state.value = upsert.state.copy(statusMutations = upsert.state.statusMutations - key)
            upsert.projectedTask
        }
    }

    suspend fun completeStatusMutationWithoutProjection(
        permit: SharedTasksStatusMutationPermit
    ): TaskSummary? {
        bindCurrentOwnerIdentity()
        return loadMutex.withLock {
            if (!isStatusMutationCurrentLocked(permit)) return@withLock null
            val key = SharedTasksTaskKey(permit.serverId, permit.taskId)
            val upsert = state.value.commitStatusMutationResponse(permit, permit.optimisticTask)
            state.value = upsert.state.copy(statusMutations = upsert.state.statusMutations - key)
            upsert.projectedTask
        }
    }

    suspend fun rollbackStatusMutation(
        permit: SharedTasksStatusMutationPermit
    ): TaskSummary? {
        bindCurrentOwnerIdentity()
        return loadMutex.withLock {
            if (!isStatusMutationCurrentLocked(permit)) return@withLock null
            val key = SharedTasksTaskKey(permit.serverId, permit.taskId)
            val restored = state.value.projectTaskMutation(permit.serverId, permit.previousTask)
            state.value = restored.copy(statusMutations = restored.statusMutations - key)
            permit.previousTask
        }
    }

    private suspend fun isCurrentServerLocked(serverId: String): Boolean {
        val provider = currentServerIdProvider ?: return true
        return provider().normalizedTasksStoreId() == serverId
    }

    private suspend fun isStatusMutationCurrentLocked(permit: SharedTasksStatusMutationPermit): Boolean {
        if (
            ownerGeneration != permit.ownerGeneration ||
            ownerIdentity != permit.ownerIdentity
        ) {
            return false
        }
        val current = state.value
        val key = SharedTasksTaskKey(permit.serverId, permit.taskId)
        if (current.statusMutations[key] != permit) return false
        if (
            !isCurrentServerLocked(permit.serverId) ||
            current.taskProjectionRoutes[key]?.channelId != permit.channelId
        ) {
            retireStatusMutationLocked(permit)
            return false
        }
        return true
    }

    private fun retireStatusMutationLocked(permit: SharedTasksStatusMutationPermit) {
        val current = state.value
        val key = SharedTasksTaskKey(permit.serverId, permit.taskId)
        if (current.statusMutations[key] != permit) return
        val route = current.taskProjectionRoutes[key]
        val canonicalTask = current.canonicalTaskFacts[permit.taskId]?.withTaskProjectionRoute(route)
        val retired =
            if (canonicalTask == null) {
                current
            } else {
                current.projectTaskMutation(permit.serverId, canonicalTask)
            }
        state.value = retired.copy(statusMutations = retired.statusMutations - key)
    }

    /**
     * Synchronous fixture seam for stores without an owner provider. Production realtime deletion
     * uses [removeTaskForCurrentOwner] so an old-account callback cannot clear current data.
     */
    /** Reply ids already counted ([bumpTaskConversationReplyCount]), oldest first; bounded. */
    private val countedReplyKeys = ArrayDeque<String>()
    private val countedReplyKeySet = mutableSetOf<String>()

    /**
     * Task v2 (web `bumpTaskConversationReplyCount`): a reply in task [taskId]'s own conversation
     * (`message:new` with `conversationContext.channelType = "task"`) adds one to its
     * `conversationReplyCount` until the next task list carries the server's count. The server sends
     * no `task:updated` for a reply. Each [messageId] counts once (the frame can reach both the
     * conversation's room and the reader's own room); a task not loaded here is left alone.
     */
    suspend fun bumpTaskConversationReplyCount(
        serverId: String,
        taskId: TaskId,
        messageId: MessageId,
        incrementUnread: Boolean = false,
    ): Boolean {
        bindCurrentOwnerIdentity()
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return false
        return loadMutex.withLock {
            val fact = state.value.canonicalTaskFacts[taskId] ?: return@withLock false
            val key = "$normalizedServerId:${messageId.value}"
            if (!countedReplyKeySet.add(key)) return@withLock false
            countedReplyKeys.addLast(key)
            while (countedReplyKeys.size > CountedReplyKeyLimit) countedReplyKeySet.remove(countedReplyKeys.removeFirst())
            val shouldIncrementUnread =
                incrementUnread &&
                    fact.conversationFollowed != false &&
                    (fact.conversationUnreadCount != null || fact.conversationFollowed == true)
            // slock#19439 (web taskStore.ts): an unknown reply count (`null`) stays unknown
            // ("one more than unknown is not 1") until `/reply-counts` or a full read fills it.
            val nextReplyCount = fact.conversationReplyCount?.plus(1)
            if (nextReplyCount == fact.conversationReplyCount && !shouldIncrementUnread) {
                return@withLock false
            }
            val bumped =
                if (shouldIncrementUnread) {
                    fact.copy(
                        conversationReplyCount = nextReplyCount,
                        conversationUnreadCount = (fact.conversationUnreadCount ?: 0) + 1,
                        conversationUnreadReported = true,
                    )
                } else {
                    fact.copy(conversationReplyCount = nextReplyCount)
                }
            val current = state.value
            state.value =
                current.copy(
                    canonicalTaskFacts = current.canonicalTaskFacts + (taskId to bumped),
                    serverSnapshots = current.serverSnapshots.reprojectServerTask(bumped, current.taskProjectionRoutes),
                    channelSnapshots = current.channelSnapshots.reprojectChannelTask(bumped, current.taskProjectionRoutes),
                )
            true
        }
    }

    /**
     * Per-channel live snapshot epoch for reply-count hydration (`slock#19439`):
     * - `0L` while only an offline stand-in (or nothing) is loaded for `(serverId, channelId)` so
     *   stand-in rows wait for live `canonicalTaskFacts` before requesting `/reply-counts`.
     * - `1L` when live data is present via server/realtime upserts before a channel snapshot load.
     * - `2L, 3L, ...` incremented strictly on each live `Channel` snapshot commit (initial live
     *   load, pull-to-refresh, reconnect, post-join reload) — never bumped by reply-count hydration
     *   or unrelated channels' traffic.
     */
    @RaftCoreInternalApi fun liveChannelReplyCountEpochFlow(serverId: String, channelId: ChannelId): Flow<Long> {
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return flowOf(0L)
        val normalizedChannelId = channelId.value.normalizedTasksStoreId() ?: return flowOf(0L)
        val key = SharedTasksChannelKey(normalizedServerId, normalizedChannelId)
        return state
            .map { current -> current.liveChannelReplyCountEpoch(normalizedServerId, key) }
            .distinctUntilChanged()
    }

    @RaftCoreInternalApi fun currentLiveChannelReplyCountEpoch(serverId: String, channelId: ChannelId): Long {
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return 0L
        val normalizedChannelId = channelId.value.normalizedTasksStoreId() ?: return 0L
        return state.value.liveChannelReplyCountEpoch(
            normalizedServerId,
            SharedTasksChannelKey(normalizedServerId, normalizedChannelId),
        )
    }

    private fun SharedTasksDataStoreState.liveChannelReplyCountEpoch(
        normalizedServerId: String,
        channelKey: SharedTasksChannelKey,
    ): Long {
        val explicitChannelLoads = channelLiveRefreshCounts[channelKey] ?: 0L
        if (explicitChannelLoads > 0L) return explicitChannelLoads
        return if (channelSnapshots[channelKey] != null || serverSnapshots[normalizedServerId] != null) 1L else 0L
    }

    /**
     * Backfills `conversationReplyCount` for channel tasks whose count was omitted by
     * `GET /api/tasks/channel/:id` (slock#19439, web `setTaskConversationReplyCounts`).
     *
     * Only tasks already routed for [serverId] (`taskProjectionRoutes`) are updated, and by default
     * ([overwriteKnown] == false) a count already known (e.g. filled by a newer `task:updated`,
     * single-task read, or [bumpTaskConversationReplyCount] while `/reply-counts` was in flight)
     * is not overwritten. Snapshots are updated in a single O(N) pass per snapshot.
     */
    suspend fun applyTaskConversationReplyCounts(
        serverId: String,
        counts: Map<TaskId, Int>,
        expectedOwnerIdentity: String? = null,
        overwriteKnown: Boolean = false,
    ): Boolean {
        bindCurrentOwnerIdentity()
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return false
        if (counts.isEmpty()) return false
        val normalizedExpectedOwner = expectedOwnerIdentity?.trim()?.takeIf { it.isNotEmpty() }
        return loadMutex.withLock {
            if (normalizedExpectedOwner != null && ownerIdentity != normalizedExpectedOwner) {
                return@withLock false
            }
            val current = state.value
            val updatedById = LinkedHashMap<TaskId, TaskSummary>()
            counts.forEach { (taskId, rawCount) ->
                val count = rawCount.coerceAtLeast(0)
                if (SharedTasksTaskKey(normalizedServerId, taskId) !in current.taskProjectionRoutes) return@forEach
                val fact = current.canonicalTaskFacts[taskId] ?: return@forEach
                if (!overwriteKnown && fact.conversationReplyCount != null) return@forEach
                if (fact.conversationReplyCount == count) return@forEach
                updatedById[taskId] = fact.copy(conversationReplyCount = count)
            }
            if (updatedById.isEmpty()) return@withLock false
            state.value =
                current.copy(
                    canonicalTaskFacts = current.canonicalTaskFacts + updatedById,
                    serverSnapshots = current.serverSnapshots.reprojectServerTasksBatch(updatedById, current.taskProjectionRoutes),
                    channelSnapshots = current.channelSnapshots.reprojectChannelTasksBatch(updatedById, current.taskProjectionRoutes),
                )
            true
        }
    }

    /**
     * The reader read a task conversation here ([conversationChannelId], the channel the read
     * receipt names): the board's unread pixel on that task goes at once (slock #17919, cleared
     * server-side by the same `POST /channels/:id/read`); the next board page carries the server's
     * count. The task is [taskId] when the caller knows it (Activity's row for that conversation),
     * else the one whose canonical conversation is that channel. Board pages (`detail=summary`)
     * leave the conversation id out, and a joint channel's local copy has its own id: a read the
     * task can't be found for is cleared by the next page read. Returns whether a task changed.
     */
    suspend fun markTaskConversationRead(serverId: String, conversationChannelId: ChannelId, taskId: TaskId? = null): Boolean {
        bindCurrentOwnerIdentity()
        if (serverId.normalizedTasksStoreId() == null) return false
        val channelId = conversationChannelId.value.normalizedTasksStoreId() ?: return false
        return loadMutex.withLock {
            val current = state.value
            val read =
                current.canonicalTaskFacts.values
                    .filter { fact -> (fact.id == taskId || fact.conversationChannelId?.value == channelId) && (fact.conversationUnreadCount ?: 0) > 0 }
                    .map { fact -> fact.copy(conversationUnreadCount = 0, conversationUnreadReported = true) }
            if (read.isEmpty()) return@withLock false
            var serverSnapshots = current.serverSnapshots
            var channelSnapshots = current.channelSnapshots
            read.forEach { fact ->
                serverSnapshots = serverSnapshots.reprojectServerTask(fact, current.taskProjectionRoutes)
                channelSnapshots = channelSnapshots.reprojectChannelTask(fact, current.taskProjectionRoutes)
            }
            state.value =
                current.copy(
                    canonicalTaskFacts = current.canonicalTaskFacts + read.associateBy { it.id },
                    serverSnapshots = serverSnapshots,
                    channelSnapshots = channelSnapshots,
                )
            true
        }
    }

    /**
     * Applies a remote/server read-state update with non-zero unread or `markedUnread` onto the
     * matching task row so the board's unread indicator turns on in realtime across devices.
     */
    suspend fun updateTaskConversationUnread(
        serverId: String,
        conversationChannelId: ChannelId,
        taskId: TaskId? = null,
        unreadCount: Int,
    ): Boolean {
        bindCurrentOwnerIdentity()
        if (serverId.normalizedTasksStoreId() == null) return false
        val channelId = conversationChannelId.value.normalizedTasksStoreId() ?: return false
        val nextUnread = unreadCount.coerceAtLeast(0)
        return loadMutex.withLock {
            val current = state.value
            val updated =
                current.canonicalTaskFacts.values
                    .filter { fact ->
                        (fact.id == taskId || fact.conversationChannelId?.value == channelId) &&
                            fact.conversationFollowed != false &&
                            fact.conversationUnreadCount != nextUnread
                    }
                    .map { fact -> fact.copy(conversationUnreadCount = nextUnread, conversationUnreadReported = true) }
            if (updated.isEmpty()) return@withLock false
            var serverSnapshots = current.serverSnapshots
            var channelSnapshots = current.channelSnapshots
            updated.forEach { fact ->
                serverSnapshots = serverSnapshots.reprojectServerTask(fact, current.taskProjectionRoutes)
                channelSnapshots = channelSnapshots.reprojectChannelTask(fact, current.taskProjectionRoutes)
            }
            state.value =
                current.copy(
                    canonicalTaskFacts = current.canonicalTaskFacts + updated.associateBy { it.id },
                    serverSnapshots = serverSnapshots,
                    channelSnapshots = channelSnapshots,
                )
            true
        }
    }

    fun removeTask(serverId: String, taskId: TaskId) {
        if (ownerIdentityProvider != null) return
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return
        state.update { current ->
            current.removeTaskState(normalizedServerId, taskId)
        }
    }

    suspend fun removeTaskForCurrentOwner(serverId: String, taskId: TaskId): Boolean {
        bindCurrentOwnerIdentity()
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return false
        return loadMutex.withLock {
            state.value = state.value.removeTaskState(normalizedServerId, taskId)
            true
        }
    }

    /**
     * The loaded task scopes currently held in memory for [serverId] (`Server` and/or loaded
     * `Channel` scopes) so incremental sync resnapshots refresh only lists the app actually loaded.
     */
    fun heldScopesForServer(serverId: String): SharedTasksHeldScopes {
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return SharedTasksHeldScopes(false, emptySet())
        val current = state.value
        val hasServer = current.serverSnapshotStatuses[normalizedServerId] == SharedTasksDataStoreStatus.Loaded
        val channels =
            current.channelSnapshotStatuses
                .asSequence()
                .filter { (key, status) ->
                    key.serverId == normalizedServerId &&
                        key.channelId != null &&
                        status == SharedTasksDataStoreStatus.Loaded
                }
                .mapNotNullTo(LinkedHashSet()) { (key, _) -> key.channelId }
        return SharedTasksHeldScopes(hasServerSnapshot = hasServer, channelIds = channels)
    }

    /**
     * Forces a fresh snapshot load for incremental sync, retiring any older load already in flight
     * (which may predate the sync change) so its late answer cannot overwrite the resnapshot.
     */
    suspend fun reloadSnapshotForSync(
        serverId: String,
        scope: SharedTasksScope,
        fetch: suspend () -> DataResult<TaskSnapshot>,
    ): DataResult<TaskSnapshot> {
        bindCurrentOwnerIdentity()
        val normalizedServerId = serverId.normalizedTasksStoreId()
            ?: return DataResult.Error(ScreenError(code = "selected_server_missing", retryable = false))
        val key = SharedTasksSnapshotLoadKey(normalizedServerId, scope)
        val created =
            loadMutex.withLock {
                loadsInFlight.remove(key)
                createSnapshotLoad(key, fetch).also { candidate ->
                    loadsInFlight[key] = candidate
                }
            }
        created.start()
        return created.await()
    }

    /**
     * Applies incremental-sync `task` upserts and channel-scoped deletes for [serverId] in order,
     * folded under [loadMutex] and published as a single state update.
     */
    suspend fun applySyncedTaskChangesForCurrentOwner(
        serverId: String,
        mutations: List<SharedSyncedTaskMutation>,
    ): SharedSyncedTaskApplyResult {
        if (mutations.isEmpty()) return SharedSyncedTaskApplyResult()
        bindCurrentOwnerIdentity()
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return SharedSyncedTaskApplyResult()
        return loadMutex.withLock {
            var next = state.value
            val outcomes = ArrayList<SharedTaskFactFoldOutcome>()
            val conflictedChannels = LinkedHashSet<String>()
            for (mutation in mutations) {
                when (mutation) {
                    is SharedSyncedTaskMutation.Upsert -> {
                        val upsert = next.upsertTaskState(normalizedServerId, mutation.task, supersedeStatusMutation = true)
                        next = upsert.state
                        outcomes += upsert.outcome
                        if (upsert.outcome == SharedTaskFactFoldOutcome.Conflict) {
                            mutation.task.channelId?.value.normalizedTasksStoreId()?.let { conflictedChannels += it }
                        }
                    }
                    is SharedSyncedTaskMutation.Delete -> {
                        next = next.removeTaskFromChannelState(normalizedServerId, mutation.channelId.value, mutation.taskId)
                    }
                }
            }
            next.serverSnapshots[normalizedServerId]?.projectionIndex
            state.value = next
            SharedSyncedTaskApplyResult(outcomes = outcomes, conflictedChannelIds = conflictedChannels)
        }
    }

    /**
     * Drops a channel's tasks from [serverId]'s memory projection (its channel snapshot, its slice
     * of the server snapshot, its local routes, and any in-flight channel load) without touching
     * unrelated channels or other servers.
     */
    suspend fun dropChannelTasksForSync(serverId: String, channelId: String) {
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return
        val normalizedChannelId = channelId.normalizedTasksStoreId() ?: return
        val channelScope = SharedTasksScope.Channel(ChannelId(normalizedChannelId))
        val listKey = normalizedServerId to channelScope.offlineListId()
        val loadKey = SharedTasksSnapshotLoadKey(normalizedServerId, channelScope)
        val offlineOwner =
            loadMutex.withLock {
                synchronized(offlineLock) {
                    offlineBlockedLists += listKey
                    offlineReopenedLists -= listKey
                    persistedHashes -= listKey
                }
                loadsInFlight.remove(loadKey)
                state.update { current ->
                    val keepChannel: (SharedTasksChannelKey) -> Boolean = {
                        !(it.serverId == normalizedServerId && it.channelId == normalizedChannelId)
                    }
                    val nextServerSnapshots =
                        current.serverSnapshots[normalizedServerId]?.let { snapshot ->
                            val remaining =
                                snapshot.tasks.filterNot { it.channelId?.value.normalizedTasksStoreId() == normalizedChannelId }
                            if (remaining.size == snapshot.tasks.size) {
                                current.serverSnapshots
                            } else {
                                current.serverSnapshots +
                                    (normalizedServerId to snapshot.copy(tasks = remaining, summaryCounts = remaining.summaryCounts()))
                            }
                        } ?: current.serverSnapshots
                    val nextRoutes =
                        current.taskProjectionRoutes.filterNot { (key, route) ->
                            key.serverId == normalizedServerId &&
                                route.channelId?.value.normalizedTasksStoreId() == normalizedChannelId
                        }
                    val routedTaskIds = nextRoutes.keys.mapTo(mutableSetOf()) { it.taskId }
                    val nextStatusMutations =
                        current.statusMutations.filterNot { (key, permit) ->
                            key.serverId == normalizedServerId &&
                                permit.channelId.value.normalizedTasksStoreId() == normalizedChannelId
                        }
                    current.copy(
                        serverSnapshots = nextServerSnapshots,
                        channelSnapshots = current.channelSnapshots.filterKeys(keepChannel),
                        channelSnapshotStatuses = current.channelSnapshotStatuses.filterKeys(keepChannel),
                        channelSnapshotRevisions = current.channelSnapshotRevisions.filterKeys(keepChannel),
                        channelLiveRefreshCounts = current.channelLiveRefreshCounts.filterKeys(keepChannel),
                        offlineChannelStandIns = current.offlineChannelStandIns.filterKeys(keepChannel),
                        statusMutations = nextStatusMutations,
                        taskProjectionRoutes = nextRoutes,
                        canonicalTaskFacts = current.canonicalTaskFacts.filterKeys { it in routedTaskIds },
                        canonicalConflicts = current.canonicalConflicts.filterTo(mutableSetOf()) { it in routedTaskIds },
                    )
                }
                synchronized(freshnessLock) {
                    exactChannelSnapshotMarks.remove(SharedTasksChannelKey(normalizedServerId, normalizedChannelId))
                }
                TasksOfflineOwner.fromOwnerIdentity(state.value.ownerIdentity)
            }
        val lists = offlineLists
        if (lists != null && offlineOwner != null) {
            runCatchingPreservingCancellation {
                lists.remove(offlineOwner, normalizedServerId, channelScope)
            }
        }
    }

    private fun applyCanonicalChannelEntities(entityState: ChannelEntityStoreState) {
        if (entityState.isEmpty()) return
        val touchedServers = entityState.touchedServerIds()
        state.update { current ->
            var changed = false
            val nextServerSnapshots =
                if (current.serverSnapshots.isEmpty()) {
                    current.serverSnapshots
                } else {
                    current.serverSnapshots.mapValues { (serverId, snapshot) ->
                        if (serverId !in touchedServers) {
                            snapshot
                        } else {
                            val patched = snapshot.withCanonicalChannelEntities(serverId, entityState)
                            if (patched !== snapshot) changed = true
                            patched
                        }
                    }
                }
            val nextChannelSnapshots =
                if (current.channelSnapshots.isEmpty()) {
                    current.channelSnapshots
                } else {
                    current.channelSnapshots.mapValues { (key, snapshot) ->
                        if (key.serverId !in touchedServers) {
                            snapshot
                        } else {
                            val patched = snapshot.withCanonicalChannelEntities(key.serverId, entityState)
                            if (patched !== snapshot) changed = true
                            patched
                        }
                    }
                }
            val nextOfflineStandIns =
                if (current.offlineChannelStandIns.isEmpty()) {
                    current.offlineChannelStandIns
                } else {
                    current.offlineChannelStandIns.mapValues { (key, snapshot) ->
                        if (key.serverId !in touchedServers) {
                            snapshot
                        } else {
                            val patched = snapshot.withCanonicalChannelEntities(key.serverId, entityState)
                            if (patched !== snapshot) changed = true
                            patched
                        }
                    }
                }
            val nextTaskMutations =
                if (current.taskMutations.isEmpty()) {
                    current.taskMutations
                } else {
                    current.taskMutations.mapValues { (key, mutation) ->
                        val task = mutation.task
                        if (key.serverId !in touchedServers || task == null) {
                            mutation
                        } else {
                            val patched = task.withCanonicalChannelEntity(key.serverId, entityState)
                            if (patched !== task) {
                                changed = true
                                mutation.copy(task = patched)
                            } else {
                                mutation
                            }
                        }
                    }
                }
            val nextStatusMutations =
                if (current.statusMutations.isEmpty()) {
                    current.statusMutations
                } else {
                    current.statusMutations.mapValues { (key, permit) ->
                        if (key.serverId !in touchedServers) {
                            permit
                        } else {
                            val prev = permit.previousTask.withCanonicalChannelEntity(key.serverId, entityState)
                            val opt = permit.optimisticTask.withCanonicalChannelEntity(key.serverId, entityState)
                            if (prev !== permit.previousTask || opt !== permit.optimisticTask) {
                                changed = true
                                permit.copy(previousTask = prev, optimisticTask = opt)
                            } else {
                                permit
                            }
                        }
                    }
                }
            val nextRoutes =
                if (current.taskProjectionRoutes.isEmpty()) {
                    current.taskProjectionRoutes
                } else {
                    current.taskProjectionRoutes.mapValues { (key, route) ->
                        val cid = route.channelId?.value.normalizedTasksStoreId()
                        if (key.serverId !in touchedServers || cid == null || isAgentLoungeSlug(route.channelName)) {
                            route
                        } else if (current.canonicalTaskFacts[key.taskId]?.channelType.equals("dm", ignoreCase = true)) {
                            route
                        } else {
                            val entity = entityState.entityOf(key.serverId, cid)
                            val pending = if (entity == null) entityState.pendingPatchOf(key.serverId, cid) else null
                            if (entity?.loungeAgentId != null) {
                                route
                            } else {
                                val nextName = entity?.name ?: pending?.name
                                if (nextName != null && nextName != route.channelName) {
                                    changed = true
                                    route.copy(channelName = nextName)
                                } else {
                                    route
                                }
                            }
                        }
                    }
                }
            val nextCanonicalFacts =
                if (current.canonicalTaskFacts.isEmpty()) {
                    current.canonicalTaskFacts
                } else {
                    val serverByTaskId = HashMap<TaskId, String>()
                    current.taskProjectionRoutes.keys.forEach { key ->
                        if (key.serverId in touchedServers && key.taskId !in serverByTaskId) {
                            serverByTaskId[key.taskId] = key.serverId
                        }
                    }
                    touchedServers.forEach { serverId ->
                        current.serverSnapshots[serverId]?.tasks?.forEach { task ->
                            if (task.id !in serverByTaskId) {
                                serverByTaskId[task.id] = serverId
                            }
                        }
                    }
                    current.channelSnapshots.forEach { (key, snapshot) ->
                        if (key.serverId in touchedServers) {
                            snapshot.tasks.forEach { task ->
                                if (task.id !in serverByTaskId) {
                                    serverByTaskId[task.id] = key.serverId
                                }
                            }
                        }
                    }
                    if (serverByTaskId.isEmpty()) {
                        current.canonicalTaskFacts
                    } else {
                        current.canonicalTaskFacts.mapValues { (taskId, task) ->
                            val serverId = serverByTaskId[taskId] ?: return@mapValues task
                            val patched = task.withCanonicalChannelEntity(serverId, entityState)
                            if (patched !== task) changed = true
                            patched
                        }
                    }
                }
            if (!changed) {
                current
            } else {
                current.copy(
                    serverSnapshots = nextServerSnapshots,
                    channelSnapshots = nextChannelSnapshots,
                    offlineChannelStandIns = nextOfflineStandIns,
                    taskMutations = nextTaskMutations,
                    statusMutations = nextStatusMutations,
                    taskProjectionRoutes = nextRoutes,
                    canonicalTaskFacts = nextCanonicalFacts,
                    projectionRevision = current.projectionRevision + 1L,
                )
            }
        }
    }

    /**
     * Patches `channelName` and/or `channelType` on every held [TaskSummary] and projection route
     * for ([serverId], [channelId]) across server snapshots, channel snapshots, offline stand-ins,
     * canonical task facts, and in-flight mutations. Updating [state] automatically wakes the
     * [offlineLists] write-through mirror so `TaskListResourceSpec` stays current on disk.
     */
    fun applyChannelMetadataUpdated(
        serverId: ServerId,
        channelId: ChannelId,
        newName: String? = null,
        channelType: String? = null,
    ) {
        val normalizedServerId = serverId.value.normalizedTasksStoreId() ?: return
        val normalizedChannelId = channelId.value.normalizedTasksStoreId() ?: return
        val cleanName = newName?.trim()?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }
        val cleanType = channelType?.trim()?.lowercase()?.takeIf { it == "channel" || it == "private" || it == "joint" }
        if (cleanName == null && cleanType == null) return

        fun TaskSummary.withUpdatedChannel(): TaskSummary {
            if (this.channelType == "dm" || this.channelId?.value.normalizedTasksStoreId() != normalizedChannelId) {
                return this
            }
            val nextName = cleanName ?: channelName
            val nextType = cleanType ?: this.channelType
            return if (nextName != channelName || nextType != this.channelType) {
                copy(channelName = nextName, channelType = nextType)
            } else {
                this
            }
        }

        fun TaskSnapshot.withUpdatedChannel(): TaskSnapshot {
            var changed = false
            val nextTasks =
                tasks.map { task ->
                    val patched = task.withUpdatedChannel()
                    if (patched !== task) changed = true
                    patched
                }
            return if (changed) copy(tasks = nextTasks) else this
        }

        state.update { current ->
            var changed = false
            val nextServerSnapshots =
                current.serverSnapshots[normalizedServerId]?.let { snapshot ->
                    val patched = snapshot.withUpdatedChannel()
                    if (patched !== snapshot) {
                        changed = true
                        current.serverSnapshots + (normalizedServerId to patched)
                    } else {
                        current.serverSnapshots
                    }
                } ?: current.serverSnapshots
            val nextChannelSnapshots =
                if (current.channelSnapshots.isEmpty()) {
                    current.channelSnapshots
                } else {
                    current.channelSnapshots.mapValues { (key, snapshot) ->
                        if (key.serverId != normalizedServerId || key.channelId != normalizedChannelId) {
                            snapshot
                        } else {
                            val patched = snapshot.withUpdatedChannel()
                            if (patched !== snapshot) changed = true
                            patched
                        }
                    }
                }
            val nextOfflineStandIns =
                if (current.offlineChannelStandIns.isEmpty()) {
                    current.offlineChannelStandIns
                } else {
                    current.offlineChannelStandIns.mapValues { (key, snapshot) ->
                        if (key.serverId != normalizedServerId || key.channelId != normalizedChannelId) {
                            snapshot
                        } else {
                            val patched = snapshot.withUpdatedChannel()
                            if (patched !== snapshot) changed = true
                            patched
                        }
                    }
                }
            val nextTaskMutations =
                if (current.taskMutations.isEmpty()) {
                    current.taskMutations
                } else {
                    current.taskMutations.mapValues { (key, mutation) ->
                        val task = mutation.task
                        if (key.serverId != normalizedServerId || task == null) {
                            mutation
                        } else {
                            val patched = task.withUpdatedChannel()
                            if (patched !== task) {
                                changed = true
                                mutation.copy(task = patched)
                            } else {
                                mutation
                            }
                        }
                    }
                }
            val nextStatusMutations =
                if (current.statusMutations.isEmpty()) {
                    current.statusMutations
                } else {
                    current.statusMutations.mapValues { (key, permit) ->
                        if (key.serverId != normalizedServerId) {
                            permit
                        } else {
                            val prev = permit.previousTask.withUpdatedChannel()
                            val opt = permit.optimisticTask.withUpdatedChannel()
                            if (prev !== permit.previousTask || opt !== permit.optimisticTask) {
                                changed = true
                                permit.copy(previousTask = prev, optimisticTask = opt)
                            } else {
                                permit
                            }
                        }
                    }
                }
            val nextRoutes =
                if (current.taskProjectionRoutes.isEmpty() || cleanName == null) {
                    current.taskProjectionRoutes
                } else {
                    current.taskProjectionRoutes.mapValues { (key, route) ->
                        if (
                            key.serverId == normalizedServerId &&
                            route.channelId?.value.normalizedTasksStoreId() == normalizedChannelId &&
                            route.channelName != cleanName
                        ) {
                            changed = true
                            route.copy(channelName = cleanName)
                        } else {
                            route
                        }
                    }
                }
            val nextCanonicalFacts =
                if (current.canonicalTaskFacts.isEmpty()) {
                    current.canonicalTaskFacts
                } else {
                    current.canonicalTaskFacts.mapValues { (taskId, task) ->
                        val route = current.taskProjectionRoutes[SharedTasksTaskKey(normalizedServerId, taskId)]
                        val matchesServer =
                            route != null ||
                                current.serverSnapshots[normalizedServerId]?.tasks?.any { it.id == taskId } == true ||
                                current.channelSnapshots.any { (k, snap) ->
                                    k.serverId == normalizedServerId && snap.tasks.any { it.id == taskId }
                                }
                        if (!matchesServer) {
                            task
                        } else {
                            val patched = task.withUpdatedChannel()
                            if (patched !== task) changed = true
                            patched
                        }
                    }
                }
            if (!changed) {
                current
            } else {
                current.copy(
                    serverSnapshots = nextServerSnapshots,
                    channelSnapshots = nextChannelSnapshots,
                    offlineChannelStandIns = nextOfflineStandIns,
                    taskMutations = nextTaskMutations,
                    statusMutations = nextStatusMutations,
                    taskProjectionRoutes = nextRoutes,
                    canonicalTaskFacts = nextCanonicalFacts,
                    projectionRevision = current.projectionRevision + 1L,
                )
            }
        }
    }

    /**
     * Patches `channelName` on every held [TaskSummary] and projection route for
     * ([serverId], [channelId]) across server snapshots, channel snapshots, offline stand-ins,
     * canonical task facts, and in-flight mutations. Updating [state] automatically wakes the
     * [offlineLists] write-through mirror so `TaskListResourceSpec` stays current on disk.
     */
    fun applyChannelRenamed(
        serverId: ServerId,
        channelId: ChannelId,
        newName: String,
    ) = applyChannelMetadataUpdated(serverId = serverId, channelId = channelId, newName = newName)

    private fun recordExactChannelSnapshotFresh(serverId: String, scope: SharedTasksScope) {
        if (scope !is SharedTasksScope.Channel) return
        val normalizedChannelId = scope.channelId.value.normalizedTasksStoreId() ?: return
        val activeOwner = state.value.ownerIdentity
        synchronized(freshnessLock) {
            exactChannelSnapshotMarks[SharedTasksChannelKey(serverId, normalizedChannelId)] =
                ExactChannelSnapshotFreshness(ownerIdentity = activeOwner, mark = timeSource.markNow())
        }
    }

    /**
     * True when an exact [SharedTasksScope.Channel] snapshot for ([serverId], [channelId]) was
     * authoritatively loaded from the network within [maxAge] for the active owner and has no
     * canonical conflicts requiring refetch. Offline-hydrated or server-derived projections
     * return false.
     */
    fun isExactChannelSnapshotFresh(
        serverId: String?,
        channelId: ChannelId?,
        maxAge: Duration,
        expectedOwnerIdentity: String? = null,
    ): Boolean {
        if (!maxAge.isPositive()) return false
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return false
        val normalizedChannelId = channelId?.value.normalizedTasksStoreId() ?: return false
        val current = state.value
        val normalizedExpectedOwner =
            if (ownerIdentityProvider != null) {
                val owner = expectedOwnerIdentity?.trim()?.takeIf { it.isNotBlank() } ?: return false
                if (!current.ownerIdentityBound || current.ownerIdentity != owner) return false
                owner
            } else {
                null
            }
        val slice = current.selectChannelProjection(serverId = normalizedServerId, channelId = normalizedChannelId, channelName = null)
        if (!slice.isExactScopeLoaded || slice.needsCanonicalRefetch) return false
        val entry =
            synchronized(freshnessLock) {
                exactChannelSnapshotMarks[SharedTasksChannelKey(normalizedServerId, normalizedChannelId)]
            } ?: return false
        if (normalizedExpectedOwner != null && entry.ownerIdentity != normalizedExpectedOwner) return false
        return entry.mark.elapsedNow() < maxAge
    }

    fun channelProjectionFlow(
        serverId: String?,
        channelId: String?,
        channelName: String?
    ): Flow<SharedTasksProjectionSlice> =
        flow {
            bindCurrentOwnerIdentity()
            emitAll(
                state
                    .map { current -> current.selectChannelProjection(serverId, channelId, channelName) }
                    .distinctUntilChanged()
            )
        }

    fun projectionFlow(
        serverId: String?,
        scope: SharedTasksScope
    ): Flow<SharedTasksProjectionSlice> =
        when (scope) {
            SharedTasksScope.Server ->
                flow {
                    bindCurrentOwnerIdentity()
                    emitAll(
                        state
                            .map { current -> current.selectServerProjection(serverId) }
                            .distinctUntilChanged()
                    )
                }
            is SharedTasksScope.Channel ->
                channelProjectionFlow(
                    serverId = serverId,
                    channelId = scope.channelId.value,
                    channelName = null
                )
        }

    fun projection(
        serverId: String?,
        scope: SharedTasksScope
    ): SharedTasksProjectionSlice =
        when (scope) {
            SharedTasksScope.Server -> state.value.selectServerProjection(serverId)
            is SharedTasksScope.Channel ->
                state.value.selectChannelProjection(
                    serverId = serverId,
                    channelId = scope.channelId.value,
                    channelName = null
                )
        }

    /**
     * Live non-conflicted canonical task facts keyed by [TaskId] for read-only Activity projection
     * (`task_waiting_on_you_v0`, `shownTaskWaiting`).
     */
    @RaftCoreInternalApi fun canonicalTasksFlow(): Flow<Map<TaskId, TaskSummary>> =
        state
            .map { current ->
                if (current.canonicalConflicts.isEmpty()) {
                    current.canonicalTaskFacts
                } else {
                    current.canonicalTaskFacts - current.canonicalConflicts
                }
            }
            .distinctUntilChanged()

    @RaftCoreInternalApi fun canonicalTasksSnapshot(): Map<TaskId, TaskSummary> {
        val current = state.value
        return if (current.canonicalConflicts.isEmpty()) {
            current.canonicalTaskFacts
        } else {
            current.canonicalTaskFacts - current.canonicalConflicts
        }
    }

    /**
     * Resolves a write target only from the currently bound Server's local projection.
     * Canonical facts never carry a routable channel id; a stale revision, a conflicted
     * fact, or a missing local route therefore fails closed before any network call.
     */
    fun mutationProjection(
        serverId: String?,
        taskId: TaskId,
        expectedRevision: Long?
    ): TaskSummary? {
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return null
        return state.value.statusMutationProjection(normalizedServerId, taskId, expectedRevision)
    }

    /**
     * Personal Activity/notification identity is canonical-message scoped, while opening remains
     * Server-local. Returning one projection with N routes prevents host/peer duplicates without
     * inventing a canonical channel target.
     */
    fun notificationProjection(taskId: TaskId): SharedTaskNotificationProjection? =
        notificationProjections(listOf(taskId))[taskId]

    /**
     * Batch form of [notificationProjection]. Routes are grouped in one pass over the route
     * table, so projecting N tasks costs O(N + routes) instead of O(N * routes). Activity
     * refreshes project every task bound to the visible rows; on a Server with thousands of
     * tasks the per-task scan took seconds while the Activity store held its state lock.
     */
    fun notificationProjections(taskIds: Collection<TaskId>): Map<TaskId, SharedTaskNotificationProjection> {
        if (taskIds.isEmpty()) return emptyMap()
        val current = state.value
        val wanted =
            taskIds.filterTo(mutableSetOf()) { taskId ->
                taskId !in current.canonicalConflicts && current.canonicalTaskFacts[taskId]?.messageId != null
            }
        if (wanted.isEmpty()) return emptyMap()
        val routesByTaskId = mutableMapOf<TaskId, MutableSet<SharedTaskNotificationRoute>>()
        current.taskProjectionRoutes.forEach { (key, route) ->
            if (key.taskId !in wanted) return@forEach
            val channelId = route.channelId ?: return@forEach
            routesByTaskId
                .getOrPut(key.taskId) { mutableSetOf() }
                .add(SharedTaskNotificationRoute(serverId = key.serverId, channelId = channelId))
        }
        val projections = mutableMapOf<TaskId, SharedTaskNotificationProjection>()
        routesByTaskId.forEach { (taskId, routes) ->
            val fact = current.canonicalTaskFacts[taskId] ?: return@forEach
            val messageId = fact.messageId ?: return@forEach
            projections[taskId] =
                SharedTaskNotificationProjection(
                    taskId = taskId,
                    messageId = messageId,
                    revision = fact.revision,
                    routes = routes.sortedWith(compareBy(SharedTaskNotificationRoute::serverId, { it.channelId.value }))
                )
        }
        return projections
    }

    /**
     * Synchronous first-frame projection for an already-bound Store owner. Production Compose
     * consumers use this as collectAsState's initial value so a warm accepted task status does not
     * briefly fall back to stale message payload data before the owner-bound Flow emits.
     *
     * A missing/unbound/mismatched owner returns null. This prevents a prior principal or API
     * environment from becoming launch state while the asynchronous owner bind is still pending.
     */
    fun projectionForOwner(
        expectedOwnerIdentity: String?,
        serverId: String?,
        scope: SharedTasksScope,
        channelName: String? = null
    ): SharedTasksProjectionSlice? {
        val normalizedOwner = expectedOwnerIdentity?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val current = state.value
        if (!current.ownerIdentityBound || current.ownerIdentity != normalizedOwner) return null
        return when (scope) {
            SharedTasksScope.Server -> current.selectServerProjection(serverId)
            is SharedTasksScope.Channel ->
                current.selectChannelProjection(
                    serverId = serverId,
                    channelId = scope.channelId.value,
                    channelName = channelName
                )
        }
    }

    private fun SharedTasksDataStoreState.selectServerProjection(serverId: String?): SharedTasksProjectionSlice {
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return SharedTasksProjectionSlice()
        val snapshot = serverSnapshots[normalizedServerId] ?: return SharedTasksProjectionSlice()
        val status = serverSnapshotStatuses[normalizedServerId] ?: SharedTasksDataStoreStatus.Partial
        return snapshot.projectionSlice(
            status = status,
            isExactScopeLoaded = status == SharedTasksDataStoreStatus.Loaded,
            needsCanonicalRefetch = hasCanonicalConflictForServer(normalizedServerId),
        )
    }

    /**
     * Pre-warms a read-only offline stand-in for ([serverId], [channelId]) from [offlineLists]
     * before a durable conversation first frame renders (#proj-mobile:#687), so messages that
     * already have linked tasks or Task v2 chip lists render them on Frame 1 instead of expanding
     * once network refreshes finish.
     *
     * Guardrails:
     * - No-op when any live channel snapshot, server snapshot, or offline stand-in is already held.
     * - Fenced on both owner identity and owner generation across the off-thread disk read.
     * - Never overwrites live data, never sets `Loaded`, never re-persists to [offlineLists], and
     *   never marks [isExactChannelSnapshotFresh] true.
     */
    @RaftCoreInternalApi suspend fun prewarmOfflineChannelProjectionIfEmpty(
        serverId: String,
        channelId: ChannelId,
        expectedOwnerIdentity: String? = null,
    ): Boolean {
        val lists = offlineLists ?: return false
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return false
        val normalizedChannelId = channelId.value.normalizedTasksStoreId() ?: return false
        val channelScope = SharedTasksScope.Channel(ChannelId(normalizedChannelId))
        val channelKey = SharedTasksChannelKey(serverId = normalizedServerId, channelId = normalizedChannelId)
        val ownerSnap = currentOwnerSnapshot()
        val normalizedExpectedOwner = expectedOwnerIdentity?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedExpectedOwner != null && ownerSnap.identity != normalizedExpectedOwner) return false
        val owner = TasksOfflineOwner.fromOwnerIdentity(ownerSnap.identity) ?: return false
        val channelListId = channelScope.offlineListId()
        if (offlineBlocked(normalizedServerId, channelListId)) return false
        val currentBefore = state.value
        if (
            currentBefore.channelSnapshots[channelKey] != null ||
            currentBefore.serverSnapshots[normalizedServerId] != null ||
            currentBefore.offlineChannelStandIns[channelKey] != null
        ) {
            return false
        }
        var usedServerFallback = false
        val tasks =
            runCatchingPreservingCancellation {
                val exact = lists.read(owner, normalizedServerId, channelScope)?.tasks
                if (!exact.isNullOrEmpty()) {
                    exact
                } else if (!offlineBlocked(normalizedServerId, SharedTasksScope.Server.offlineListId())) {
                    usedServerFallback = true
                    lists.read(owner, normalizedServerId, SharedTasksScope.Server)
                        ?.tasks
                        ?.filter { task -> task.channelId?.value.normalizedTasksStoreId() == normalizedChannelId }
                        .orEmpty()
                } else {
                    emptyList()
                }
            }.getOrNull().orEmpty()
        if (tasks.isEmpty()) return false
        val overlaidTasks =
            channelEntityStore?.state?.value?.let { entityState ->
                tasks.map { task -> task.withCanonicalChannelEntity(normalizedServerId, entityState) }
            } ?: tasks
        val standIn = TaskSnapshot(tasks = overlaidTasks, summaryCounts = overlaidTasks.summaryCounts())
        // Pre-warm indexes off the UI thread before exposing the stand-in to Compose collectors.
        standIn.projectionIndex
        var committed = false
        loadMutex.withLock {
            if (ownerGeneration != ownerSnap.generation || ownerIdentity != ownerSnap.identity) return@withLock
            if (offlineBlocked(normalizedServerId, channelListId)) return@withLock
            if (usedServerFallback && offlineBlocked(normalizedServerId, SharedTasksScope.Server.offlineListId())) {
                return@withLock
            }
            state.update { current ->
                if (
                    current.channelSnapshots[channelKey] != null ||
                    current.serverSnapshots[normalizedServerId] != null ||
                    current.offlineChannelStandIns[channelKey] != null
                ) {
                    current
                } else {
                    committed = true
                    current.copy(
                        offlineChannelStandIns = current.offlineChannelStandIns + (channelKey to standIn),
                    )
                }
            }
        }
        return committed
    }

    private fun SharedTasksDataStoreState.selectChannelProjection(
        serverId: String?,
        channelId: String?,
        channelName: String?
    ): SharedTasksProjectionSlice {
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return SharedTasksProjectionSlice()
        val normalizedChannelId = channelId.normalizedTasksStoreId()
        val normalizedChannelName = channelName.normalizedTasksChannelName()
        val exactChannelKey =
            SharedTasksChannelKey(
                serverId = normalizedServerId,
                channelId = normalizedChannelId
            )
        val exactChannelSnapshot = channelSnapshots[exactChannelKey]
        val exactChannelStatus = channelSnapshotStatuses[exactChannelKey]
        val exactChannelRevision = channelSnapshotRevisions[exactChannelKey] ?: 0L
        val serverRevision = serverSnapshotRevisions[normalizedServerId] ?: 0L
        // Loaded describes completeness at capture time. Revision ordering decides whether that
        // exact channel capture is still authoritative relative to later server/realtime facts.
        if (
            exactChannelSnapshot != null &&
            exactChannelStatus == SharedTasksDataStoreStatus.Loaded &&
            exactChannelRevision >= serverRevision
        ) {
            return exactChannelSnapshot.projectionSlice(
                status = SharedTasksDataStoreStatus.Loaded,
                isExactScopeLoaded = true,
                needsCanonicalRefetch = hasCanonicalConflictForServer(normalizedServerId),
            )
        }
        val serverSnapshot = serverSnapshots[normalizedServerId]
        val serverStatus = serverSnapshotStatuses[normalizedServerId]
        if (serverSnapshot == null) {
            return if (exactChannelSnapshot == null) {
                offlineChannelStandIns[exactChannelKey]?.projectionSlice(
                    status = SharedTasksDataStoreStatus.Partial,
                    isExactScopeLoaded = false,
                    needsCanonicalRefetch = hasCanonicalConflictForServer(normalizedServerId),
                ) ?: SharedTasksProjectionSlice()
            } else {
                exactChannelSnapshot.projectionSlice(
                    status = exactChannelStatus ?: SharedTasksDataStoreStatus.Partial,
                    isExactScopeLoaded = exactChannelStatus == SharedTasksDataStoreStatus.Loaded,
                    needsCanonicalRefetch = hasCanonicalConflictForServer(normalizedServerId),
                )
            }
        }
        val resolvedStatus = serverStatus ?: SharedTasksDataStoreStatus.Partial
        val conflict = hasCanonicalConflictForServer(normalizedServerId)
        val partialOverlay =
            if (exactChannelStatus == SharedTasksDataStoreStatus.Partial) {
                exactChannelSnapshot?.tasks
            } else {
                null
            }
        if (partialOverlay == null) {
            return serverSnapshot.projectionIndex.derivedChannelSlice(
                normalizedChannelId = normalizedChannelId,
                normalizedChannelName = normalizedChannelName,
                status = resolvedStatus,
                needsCanonicalRefetch = conflict,
            )
        }
        val channelTasks =
            serverSnapshot.projectionIndex.tasksForChannel(
                normalizedChannelId = normalizedChannelId,
                normalizedChannelName = normalizedChannelName
            )
        val projectedTasks = mergeChannelTasksUpsert(channelTasks, partialOverlay)
        return SharedTasksProjectionSlice(
            status = resolvedStatus,
            isExactScopeLoaded = false,
            tasks = projectedTasks,
            needsCanonicalRefetch = conflict
        )
    }

    /**
     * `slock #16474` (`loungeFollowListing.ts::allTasks`): looks up the parent channel id of a
     * task whose own conversation channel is [conversationChannelId] on [serverId].
     */
    @RaftCoreInternalApi fun parentChannelIdForTaskConversation(
        serverId: String,
        conversationChannelId: String,
    ): String? {
        val normalizedServerId = serverId.normalizedTasksStoreId() ?: return null
        val normalizedConversationId = conversationChannelId.normalizedTasksStoreId() ?: return null
        val current = state.value
        current.serverSnapshots[normalizedServerId]
            ?.tasks
            ?.firstOrNull { it.conversationChannelId?.value == normalizedConversationId }
            ?.channelId
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        current.channelSnapshots.forEach { (key, snapshot) ->
            if (key.serverId != normalizedServerId) return@forEach
            snapshot.tasks
                .firstOrNull { it.conversationChannelId?.value == normalizedConversationId }
                ?.channelId
                ?.value
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        return null
    }

    private fun SharedTasksDataStoreState.hasCanonicalConflictForServer(serverId: String): Boolean {
        if (canonicalConflicts.isEmpty()) return false
        return taskProjectionRoutes.keys.any { key ->
            key.serverId == serverId && key.taskId in canonicalConflicts
        }
    }

    private fun SharedTasksDataStoreState.mergeTaskMutationsAfter(
        serverId: String,
        scope: SharedTasksScope,
        snapshot: TaskSnapshot,
        requestRevision: Long
    ): TaskSnapshot =
        taskMutations
            .asSequence()
            .filter { (key, mutation) -> key.serverId == serverId && mutation.revision > requestRevision }
            .sortedBy { (_, mutation) -> mutation.revision }
            .fold(snapshot) { merged, (key, mutation) ->
                val task = mutation.task
                val deletedChannelId = mutation.deletedChannelId
                when {
                    task == null && deletedChannelId == null -> merged.remove(key.taskId)
                    task == null && deletedChannelId != null ->
                        when (scope) {
                            is SharedTasksScope.Channel ->
                                if (scope.channelId.value.normalizedTasksStoreId() == deletedChannelId) {
                                    merged.remove(key.taskId)
                                } else {
                                    merged
                                }
                            SharedTasksScope.Server ->
                                if (merged.tasks.any { it.id == key.taskId && it.channelId?.value.normalizedTasksStoreId() == deletedChannelId }) {
                                    merged.remove(key.taskId)
                                } else {
                                    merged
                                }
                        }
                    task != null && scope == SharedTasksScope.Server -> merged.upsert(task)
                    task != null && scope is SharedTasksScope.Channel && task.channelId == scope.channelId -> merged.upsert(task)
                    else -> merged.remove(key.taskId)
                }
            }

    private fun SharedTasksDataStoreState.hasUnroutableTaskMutationAfter(
        serverId: String,
        requestRevision: Long
    ): Boolean =
        taskMutations.any { (key, mutation) ->
            key.serverId == serverId &&
                mutation.revision > requestRevision &&
                mutation.task?.channelId == null
        }
}

private fun SharedTasksProjectionSlice.loadedSnapshotOrNull(): TaskSnapshot? =
    if (status == SharedTasksDataStoreStatus.Loaded && isExactScopeLoaded && !needsCanonicalRefetch) {
        TaskSnapshot(tasks = tasks, summaryCounts = tasks.summaryCounts())
    } else {
        null
    }

private fun TaskSnapshot.replaceChannel(channelId: ChannelId, replacement: TaskSnapshot): TaskSnapshot {
    val replacementById = LinkedHashMap<TaskId, TaskSummary>(replacement.tasks.size)
    replacement.tasks.forEach { task ->
        if (!replacementById.containsKey(task.id)) {
            replacementById[task.id] = task
        }
    }
    val consumed = HashSet<TaskId>(replacementById.size)
    val retainedInPlace = ArrayList<TaskSummary>(tasks.size)
    var changed = false
    tasks.forEach { existing ->
        val updated = replacementById[existing.id]
        when {
            updated != null -> {
                if (consumed.add(existing.id)) {
                    retainedInPlace.add(updated)
                    if (updated != existing) changed = true
                } else {
                    changed = true
                }
            }
            existing.channelId == channelId -> {
                changed = true
            }
            else -> {
                retainedInPlace.add(existing)
            }
        }
    }
    val newlyAdded =
        if (consumed.size == replacementById.size) {
            emptyList()
        } else {
            replacementById.values.filter { task -> task.id !in consumed }
        }
    if (!changed && newlyAdded.isEmpty()) {
        return this
    }
    val merged =
        if (newlyAdded.isEmpty()) {
            retainedInPlace
        } else {
            ArrayList<TaskSummary>(newlyAdded.size + retainedInPlace.size).apply {
                addAll(newlyAdded)
                addAll(retainedInPlace)
            }
        }
    return copy(tasks = merged, summaryCounts = merged.summaryCounts())
}

private fun mergeChannelTasksUpsert(
    base: List<TaskSummary>,
    overlay: List<TaskSummary>
): List<TaskSummary> {
    if (overlay.isEmpty()) return base
    if (base.isEmpty()) {
        val deduped = LinkedHashMap<TaskId, TaskSummary>(overlay.size)
        overlay.forEach { task -> deduped[task.id] = task }
        return deduped.values.toList()
    }
    val overlayById = LinkedHashMap<TaskId, TaskSummary>(overlay.size)
    overlay.forEach { task -> overlayById[task.id] = task }
    val consumed = HashSet<TaskId>(overlayById.size)
    val result = ArrayList<TaskSummary>(base.size + overlayById.size)
    base.forEach { existing ->
        val replacement = overlayById[existing.id]
        if (replacement != null) {
            consumed.add(existing.id)
            result.add(replacement)
        } else {
            result.add(existing)
        }
    }
    overlayById.forEach { (id, task) ->
        if (id !in consumed) {
            result.add(task)
        }
    }
    return result
}

private fun String?.normalizedTasksStoreId(): String? =
    this?.trim()?.takeIf { it.isNotBlank() }

private fun String?.normalizedTasksChannelName(): String? =
    this
        ?.trim()
        ?.removePrefix("#")
        ?.takeIf { it.isNotBlank() }

private fun TaskSnapshot.upsert(task: TaskSummary): TaskSnapshot {
    var matched = false
    var changed = false
    tasks.forEach { current ->
        if (current.id == task.id) {
            matched = true
            if (current != task) changed = true
        }
    }
    if (matched && !changed) return this
    val nextTasks =
        if (matched) {
            tasks.map { current -> if (current.id == task.id) task else current }
        } else {
            tasks + task
        }
    return copy(tasks = nextTasks, summaryCounts = nextTasks.summaryCounts())
}

private fun TaskSnapshot.forChannel(channelId: ChannelId): TaskSnapshot =
    TaskSnapshot(
        tasks = tasks.filter { task -> task.channelId == channelId },
        summaryCounts = emptyMap()
    )

private fun TaskSnapshot.remove(taskId: TaskId): TaskSnapshot {
    val nextTasks = tasks.filterNot { task -> task.id == taskId }
    if (nextTasks.size == tasks.size) return this
    return copy(tasks = nextTasks, summaryCounts = nextTasks.summaryCounts())
}

/**
 * The first page of a list as stored: the [TasksOfflineListMaxTasks] most recently updated tasks, in the
 * list's order (a task created after the first page was loaded is appended last in memory, and must not
 * be the one cut).
 */
@RaftCoreInternalApi fun List<TaskSummary>.toStoredFirstPage(): List<TaskSummary> {
    if (size <= TasksOfflineListMaxTasks) return this
    val kept =
        withIndex()
            .sortedWith(compareByDescending<IndexedValue<TaskSummary>> { it.value.updatedAtLabel }.thenBy { it.index })
            .take(TasksOfflineListMaxTasks)
            .mapTo(mutableSetOf()) { it.index }
    return filterIndexed { index, _ -> index in kept }
}

/**
 * Refreshes held task scopes in [SharedTasksDataStore] for incremental sync (`task`
 * `op: "resnapshot"`, `reset` naming `"tasks"`, or an added channel scope):
 * - [channelIds] == null: refreshes the server snapshot (if held) first, then every held channel
 *   snapshot.
 * - [channelIds] != null: refreshes each named channel when that channel or the server snapshot is
 *   held.
 *
 * Returns false only when a refresh fails transiently ([RaftSyncSnapshotRead.Failed]); 403/404
 * ([RaftSyncSnapshotRead.NotReadable]) drops that scope and counts as taken so the reload ledger
 * does not retry forever.
 */
@RaftCoreInternalApi suspend fun SharedTasksDataStore.refreshForSync(
    serverId: String,
    channelIds: Set<String>?,
    isServerActive: () -> Boolean = { true },
    fetchServerPage: suspend () -> DataResult<TaskSnapshot>,
    fetchChannelTasks: suspend (ChannelId) -> DataResult<TaskSnapshot>,
): Boolean {
    if (!isServerActive()) return true
    val held = heldScopesForServer(serverId)
    if (held.isEmpty) return true
    var allSucceeded = true
    if (channelIds == null) {
        if (held.hasServerSnapshot) {
            if (!isServerActive()) return true
            val result =
                runCatchingPreservingCancellation {
                    reloadSnapshotForSync(
                        serverId = serverId,
                        scope = SharedTasksScope.Server,
                        fetch = fetchServerPage,
                    )
                }.getOrNull()
            val read = result?.taskSyncSnapshotRead() ?: RaftSyncSnapshotRead.Failed
            when (read) {
                RaftSyncSnapshotRead.Taken -> Unit
                RaftSyncSnapshotRead.NotReadable -> dropList(serverId, SharedTasksScope.Server)
                RaftSyncSnapshotRead.Failed -> allSucceeded = false
            }
        }
        for (channelId in held.channelIds) {
            if (!isServerActive()) return true
            if (!refreshChannelForSync(serverId, channelId, fetchChannelTasks)) {
                allSucceeded = false
            }
        }
    } else {
        for (rawChannelId in channelIds) {
            if (!isServerActive()) return true
            val channelId = rawChannelId.trim()
            if (channelId.isEmpty()) continue
            if (channelId !in held.channelIds && !held.hasServerSnapshot) continue
            if (!refreshChannelForSync(serverId, channelId, fetchChannelTasks)) {
                allSucceeded = false
            }
        }
    }
    return allSucceeded
}

private suspend fun SharedTasksDataStore.refreshChannelForSync(
    serverId: String,
    channelId: String,
    fetchChannelTasks: suspend (ChannelId) -> DataResult<TaskSnapshot>,
): Boolean {
    val result =
        runCatchingPreservingCancellation {
            reloadSnapshotForSync(
                serverId = serverId,
                scope = SharedTasksScope.Channel(ChannelId(channelId)),
            ) {
                fetchChannelTasks(ChannelId(channelId))
            }
        }.getOrNull() ?: return false
    return when (result.taskSyncSnapshotRead()) {
        RaftSyncSnapshotRead.Taken -> true
        RaftSyncSnapshotRead.NotReadable -> {
            dropChannelTasksForSync(serverId, channelId)
            true
        }
        RaftSyncSnapshotRead.Failed -> false
    }
}

private fun DataResult<TaskSnapshot>.taskSyncSnapshotRead(): RaftSyncSnapshotRead =
    when (this) {
        is DataResult.Error ->
            if (error.code == "tasks_404") RaftSyncSnapshotRead.NotReadable else RaftSyncSnapshotRead.Failed
        is DataResult.NoPermission ->
            if (blocker.code == "tasks_401" || blocker.code == "tasks_page_http_401") {
                RaftSyncSnapshotRead.Failed
            } else {
                syncSnapshotRead()
            }
        else -> syncSnapshotRead()
    }

private fun TaskSummary.withCanonicalChannelEntity(
    serverId: String,
    entityState: ChannelEntityStoreState,
): TaskSummary {
    if (channelType.equals("dm", ignoreCase = true) || isAgentLoungeSlug(channelName)) return this
    val cid = channelId?.value.normalizedTasksStoreId() ?: return this
    val entity = entityState.entityOf(serverId, cid)
    val pending = if (entity == null) entityState.pendingPatchOf(serverId, cid) else null
    if (entity == null && pending == null) return this
    if (entity?.loungeAgentId != null) return this
    val nextName = entity?.name ?: pending?.name ?: channelName
    val nextType = entity?.channelType ?: pending?.channelType ?: channelType
    return if (nextName != channelName || nextType != channelType) {
        copy(channelName = nextName, channelType = nextType)
    } else {
        this
    }
}

private fun TaskSnapshot.withCanonicalChannelEntities(
    serverId: String,
    entityState: ChannelEntityStoreState,
): TaskSnapshot {
    var changed = false
    val nextTasks =
        tasks.map { task ->
            val patched = task.withCanonicalChannelEntity(serverId, entityState)
            if (patched !== task) changed = true
            patched
        }
    return if (changed) copy(tasks = nextTasks) else this
}
