package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.realtime.RaftRealtimeConnectionCauses

import build.raft.app.model.ChannelId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Page size for the paginated server Tasks read (task #345), matching Web. */
@RaftCoreInternalApi const val TASKS_SERVER_PAGE_LIMIT = 200

/**
 * Whether a paginated page fetched for [requestServerId] may still be applied
 * to the store: only when the request server is known and is STILL the current
 * server. A server switch while a page is in flight must discard the page
 * instead of folding it into the new server's projection (task #345). Pure so
 * the fence is unit-testable and mutation-demonstrable.
 */
@RaftCoreInternalApi fun tasksPageServerStillCurrent(requestServerId: String?, currentServerId: String?): Boolean =
    requestServerId != null && requestServerId == currentServerId

/**
 * Whether a paginated page still belongs to the store's current owner. The
 * owner identity is server + API base + principal, so this catches a
 * same-server logout/login that a server-ID-only fence would miss (task #345).
 * When the store has no owner provider (both null) it is treated as unchanged.
 */
@RaftCoreInternalApi fun tasksPageOwnerStillCurrent(requestOwnerIdentity: String?, currentOwnerIdentity: String?): Boolean =
    requestOwnerIdentity == currentOwnerIdentity

/**
 * Owner fence for an in-flight page request (task #345, round 5): the owner
 * identity AND the owner generation must both be unchanged.
 *
 * The generation is load-bearing: the same principal logging out and back in
 * restores an EQUAL identity string, so an identity-only fence would let a page
 * fetched before logout be folded into the new session. [SharedTasksDataStore.clearOwnerData]
 * bumps the generation, so the stale page is rejected.
 */
@RaftCoreInternalApi fun tasksPageOwnerSnapshotStillCurrent(
    request: SharedTasksOwnerSnapshot?,
    current: SharedTasksOwnerSnapshot?
): Boolean =
    request?.identity == current?.identity && request?.generation == current?.generation

data class TasksUiState(
    val loadState: ScreenLoadState<TasksContent>,
    val selectedFilter: TaskStatus? = null,
    val availableFilters: List<TaskStatus> = TaskStatus.known,
    val navigationErrorCode: String? = null,
    val refreshing: Boolean = false,
    val statusUpdatingTaskIds: Set<String> = emptySet(),
    val assignUpdatingTaskIds: Set<String> = emptySet(),
    val statusUpdateErrorCode: String? = null,
    val createPendingChannelId: String? = null,
    val createErrorCode: String? = null,
    val createAttempt: Long = 0L,
    val createTerminalAttempt: Long? = null,
    // Pagination (task #345): the opaque server cursor for the next page and
    // whether one exists. `nextCursor == null` means the walk is exhausted.
    val nextCursor: String? = null,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val loadMoreErrorCode: String? = null,
    // Per-status pagination (task #363): independent cursor/hasMore per status
    // column. Consulted ONLY in per-status mode; the global triple above stays
    // the authoritative walk for the default (non-per-status) path, so #345's
    // behaviour is unchanged when this map is unused.
    val statusPages: Map<TaskStatus, TasksStatusPageState> = emptyMap(),
    /**
     * The tasks shown are the stored (offline) copy, not yet confirmed by the network: read-only (no status,
     * assignee or create) until a network answer replaces them. A failed refresh keeps them.
     */
    val standIn: Boolean = false,
    /** Selected task ids on the Tasks page (web `useTaskSelection`, slock #13852). */
    val selectedTaskIds: Set<String> = emptySet(),
    /** True while a bulk action batch is running (web `TasksSelectionBar` `busy`). */
    val batchActionInFlight: Boolean = false,
) {
    val statusUpdatingTaskId: String?
        get() = statusUpdatingTaskIds.lastOrNull() ?: assignUpdatingTaskIds.lastOrNull()

    val assignUpdatingTaskId: String?
        get() = assignUpdatingTaskIds.lastOrNull()

    fun isTaskUpdating(taskId: String): Boolean =
        taskId in statusUpdatingTaskIds || taskId in assignUpdatingTaskIds
}

/** One status column's independent pagination position (task #363). */
data class TasksStatusPageState(
    val nextCursor: String? = null,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val loadMoreErrorCode: String? = null
)

fun TasksUiState.isCreatingTasksFor(channelId: ChannelId): Boolean =
    createPendingChannelId == channelId.value

data class TasksCreateOperationId(
    val attempt: Long,
    val channelId: ChannelId
)

fun TasksUiState.ownsCreateOperation(operation: TasksCreateOperationId): Boolean =
    createAttempt == operation.attempt && createPendingChannelId == operation.channelId.value

data class TasksContent(
    val summaryCounts: Map<TaskStatus, Int>,
    val tasks: List<TaskSummary>
)

enum class TasksViewMode {
    Board,
    List
}

/**
 * Scope of a channel's Tasks panel (web `ChannelTasksFilter`, `botiverse/slock#20100`, `#20276`):
 * [All] shows every task in the channel; [ForMe] shows tasks assigned to the signed-in viewer;
 * [Working] lists what agents are actively working on in this channel right now (gated by
 * [CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY]). Choosing an assignee filter switches back to [All], and
 * picking [ForMe] clears chosen assignees; a creator filter stays with either.
 */
@RaftCoreInternalApi
enum class ChannelTasksScope(val storageKey: String) {
    All("all"),
    ForMe("mine"),
    Working("working");

    companion object {
        fun fromStorageKey(key: String): ChannelTasksScope? =
            entries.firstOrNull { it.storageKey == key }
    }
}

/**
 * Coerces [this] scope when [CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY] is off: if [ChannelTasksScope.Working]
 * was selected, falls back to [ChannelTasksScope.All] (web `ChannelTasksPanel.tsx`).
 */
@RaftCoreInternalApi
fun ChannelTasksScope.effectiveFor(workingEnabled: Boolean): ChannelTasksScope =
    if (this == ChannelTasksScope.Working && !workingEnabled) ChannelTasksScope.All else this

/**
 * Open work counted on a channel Tasks panel's `All` and `For me` badges (`botiverse/slock#20100`
 * `ACTIVE_STATUSES`): `Todo`, `In progress`, and any legacy task still in the retired `In review`.
 * `Backlog`, `Done`, `Closed`, and `Unknown` are excluded.
 */
@RaftCoreInternalApi
fun TaskStatus.isChannelTaskActive(): Boolean =
    this == TaskStatus.Todo || this == TaskStatus.InProgress || this == TaskStatus.InReview

/** Whether [this] task is assigned to the signed-in human viewer (web `ChannelTasksPanel.isTaskOnViewer`). */
@RaftCoreInternalApi
fun TaskSummary.isChannelTaskForViewer(viewerUserId: String?): Boolean {
    val cleanViewerId = viewerUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val currentAssignee = assignee ?: return false
    return currentAssignee.kind == MemberKind.Human && currentAssignee.id.value == cleanViewerId
}

/** Channel-wide active task counts for the `All` and `For me` scope segments. */
@RaftCoreInternalApi
data class ChannelTasksScopeCounts(
    val allActive: Int,
    val forMeActive: Int,
)

/**
 * Counts active tasks (`Todo`, `In progress`, retired `In review`) in a channel for `All` and
 * `For me`. Computed from the full channel task list so counts stay the channel's own regardless
 * of active Assignee/Creator filters (`botiverse/slock#20100`).
 */
@RaftCoreInternalApi
fun List<TaskSummary>.channelTasksScopeCounts(viewerUserId: String?): ChannelTasksScopeCounts {
    var allActive = 0
    var forMeActive = 0
    for (task in this) {
        if (!task.status.isChannelTaskActive()) continue
        allActive += 1
        if (task.isChannelTaskForViewer(viewerUserId)) forMeActive += 1
    }
    return ChannelTasksScopeCounts(allActive = allActive, forMeActive = forMeActive)
}

/**
 * UI-only state for the Tasks screen. Lives next to [TasksUiState] but holds purely
 * presentational concerns that don't round-trip to the API: which chip popover is open, what's
 * typed into a popover search box, what columns the user collapsed, which assignee chips are
 * checked. None of it survives process death except the Tasks page's folds, which it keeps per
 * server ([TasksPageFolds]).
 *
 * The collapsed-by-default for `backlog` / `done` / `closed` (raft-design tasks.md: Backlog is work
 * not planned now, Done and Closed only grow) mirrors the React panel — visual focus
 * stays on active work; users can expand the terminal states explicitly. Initialized via
 * [TasksPresentationState.Default] (companion factory) so the defaults are tested once.
 */
data class TasksPresentationState(
    val selectedChannelNames: Set<String> = emptySet(),
    val channelSelectorExpanded: Boolean = false,
    val selectedMode: TasksViewMode = TasksViewMode.Board,
    val collapsedStatuses: Set<TaskStatus> = setOf(TaskStatus.Backlog, TaskStatus.Done, TaskStatus.Closed),
    val selectedCreatorIds: Set<String> = emptySet(),
    val selectedAssigneeIds: Set<String> = emptySet(),
    val openFilterId: String? = null,
    val channelSearch: String = "",
    val creatorSearch: String = "",
    val assigneeSearch: String = "",
    val channelScope: ChannelTasksScope = ChannelTasksScope.All,
) {
    companion object {
        val Default = TasksPresentationState()
    }
}

/**
 * The Tasks page's folds on one server (web tasksPageStore `collapsed` / `setCollapsed`,
 * botiverse/slock eb63aec86e, #15507): what is folded or opened by hand is kept for [serverId] in
 * [preferences] and comes back when the page opens on that server again, after a server switch or
 * a restart. Each Tasks route has one for its server ([SharedTasksRouteSession.folds]). Without a
 * server or a store the folds hold for the page only, as a channel's Tasks panel's always do (web
 * ChannelTasksPanel).
 */
@RaftCoreInternalApi class TasksPageFolds(
    serverId: String?,
    private val preferences: TasksPageFoldPreferenceRepository?,
) {
    @RaftCoreInternalApi val serverId: String? = serverId?.trim()?.takeIf { it.isNotEmpty() }

    /** The folded statuses: as folded or opened by hand, else as by default (web tasksPageModel `boardColumnFolded`). */
    fun collapsedStatuses(defaults: Set<TaskStatus> = TasksPresentationState.Default.collapsedStatuses): Set<TaskStatus> {
        val byHand = serverId?.let { preferences?.folds(it) }.orEmpty()
        return TaskStatus.entries.filterTo(mutableSetOf()) { status -> byHand[status] ?: (status in defaults) }
    }

    /** [status] folded ([collapsed]) or opened by hand, kept for this server. */
    fun setCollapsed(status: TaskStatus, collapsed: Boolean) {
        val server = serverId ?: return
        val store = preferences ?: return
        store.saveFolds(server, store.folds(server) + (status to collapsed))
    }
}

data class TasksVisibleContent(
    val channelOptions: List<String>,
    val selectedChannelNames: Set<String>,
    val creatorOptions: List<MemberProfile>,
    val selectedCreatorIds: Set<String>,
    val assigneeOptions: List<MemberProfile>,
    val selectedAssigneeIds: Set<String>,
    val channelScopedContent: TasksContent,
    val filteredContent: TasksContent,
    val filteredTasks: List<TaskSummary>
)

@RaftCoreInternalApi const val TasksUnassignedAssigneeFilterId = "unassigned"

@RaftCoreInternalApi fun tasksAvailableAssigneeFilterIds(assignees: List<MemberProfile>): Set<String> =
    assignees.mapTo(mutableSetOf(TasksUnassignedAssigneeFilterId)) { it.tasksIdentityFilterId() }

data class TasksBoardColumn(
    val status: TaskStatus,
    val totalCount: Int,
    val tasks: List<TaskSummary>
)

sealed interface SharedTasksIntent {
    data object StartLoadingCurrentFilter : SharedTasksIntent
    /**
     * A snapshot to show. [endsRefresh] marks the answer of the network refresh; a projection or
     * cache replay leaves `refreshing` as it is.
     */
    data class SetResult(
        val result: DataResult<TaskSnapshot>,
        val selectedFilter: TaskStatus? = null,
        val endsRefresh: Boolean = false
    ) : SharedTasksIntent
    data class MergeRefreshResult(val result: DataResult<TaskSnapshot>, val selectedFilter: TaskStatus? = null) : SharedTasksIntent
    data class SetContent(val snapshot: TaskSnapshot, val selectedFilter: TaskStatus? = null) : SharedTasksIntent
    data class SeedContent(val snapshot: TaskSnapshot, val selectedFilter: TaskStatus? = null) : SharedTasksIntent
    /** The stored list as a read-only stand-in while the network refreshes (nothing shown yet only). */
    data class SeedStoredStandIn(val snapshot: TaskSnapshot) : SharedTasksIntent
    data class StartLoading(val filter: TaskStatus? = null) : SharedTasksIntent
    data class RefreshFailed(val errorCode: String) : SharedTasksIntent
    data class UpdateTaskStatus(val taskId: String, val nextStatus: TaskStatus) : SharedTasksIntent
    data class TaskStatusUpdateSucceeded(val task: TaskSummary) : SharedTasksIntent

    /** The task was deleted (this store's own delete): it leaves the list. */
    data class TaskRemoved(val taskId: String) : SharedTasksIntent
    data class TaskStatusUpdateFailed(val previousTask: TaskSummary, val errorCode: String) : SharedTasksIntent
    data class TaskStatusUpdateCancelled(val taskId: String, val restoredTask: TaskSummary? = null) : SharedTasksIntent
    data class TaskAssignStarted(val taskId: String, val assignee: MemberProfile?) : SharedTasksIntent
    data class TaskAssignSucceeded(val task: TaskSummary) : SharedTasksIntent
    data class TaskAssignFailed(val previousTask: TaskSummary, val errorCode: String) : SharedTasksIntent
    data class TaskAssignCancelled(val taskId: String, val restoredTask: TaskSummary? = null) : SharedTasksIntent
    data class NavigationFailed(val errorCode: String?) : SharedTasksIntent
    data class CreateTasksStarted(val operation: TasksCreateOperationId) : SharedTasksIntent
    data class CreateTasksSucceeded(
        val operation: TasksCreateOperationId,
        val snapshot: TaskSnapshot
    ) : SharedTasksIntent
    data class CreateTasksFailed(
        val operation: TasksCreateOperationId,
        val errorCode: String
    ) : SharedTasksIntent

    /** Pagination (task #345): request the next page of the current filter. */
    data object LoadMore : SharedTasksIntent

    /** Next page appended: [tasks] carry a server `nextCursor` (null = exhausted). */
    data class LoadMoreSucceeded(
        val tasks: List<TaskSummary>,
        val nextCursor: String?,
        val selectedFilter: TaskStatus? = null
    ) : SharedTasksIntent

    /** Next page failed: fail-open (keep existing items); [invalidCursor] asks the
     *  host to refresh from the head instead of retrying the same cursor. */
    data class LoadMoreFailed(
        val errorCode: String,
        val invalidCursor: Boolean = false
    ) : SharedTasksIntent

    /** Per-status pagination (task #363): request one more page for [status]. */
    data class LoadMoreStatus(val status: TaskStatus) : SharedTasksIntent

    /** Per-status seed (task #363): a column's FIRST page. Its rows and its
     *  cursor land together — publishing only the cursor would silently drop the
     *  rows and start the column at page 2 (@LoveArk's blocker). */
    data class SeedStatusPage(
        val status: TaskStatus,
        val tasks: List<TaskSummary>,
        val nextCursor: String?
    ) : SharedTasksIntent

    /** One status column's next page was appended (task #363). */
    data class LoadMoreStatusSucceeded(
        val status: TaskStatus,
        val tasks: List<TaskSummary>,
        val nextCursor: String?
    ) : SharedTasksIntent

    /** One status column's page failed (task #363): fail-open for THAT column only
     *  — other columns' cursors are untouched. */
    data class LoadMoreStatusFailed(
        val status: TaskStatus,
        val errorCode: String,
        val invalidCursor: Boolean = false
    ) : SharedTasksIntent

    /** Tasks v2 bulk selection and batch lifecycle (web `useTaskSelection` / `TasksSelectionBar`, slock #13852). */
    data class ToggleTaskSelection(val taskId: String) : SharedTasksIntent
    data class SelectTasks(val taskIds: Set<String>) : SharedTasksIntent
    data object ClearTaskSelection : SharedTasksIntent
    data class PruneTaskSelection(val availableTaskIds: Set<String>) : SharedTasksIntent
    data object BatchActionStarted : SharedTasksIntent
    data class BatchActionFinished(val failedTaskIds: List<String>) : SharedTasksIntent
}

sealed interface SharedTasksRouteIntent {
    data object Start : SharedTasksRouteIntent
    data object StartBackground : SharedTasksRouteIntent
    data object Refresh : SharedTasksRouteIntent

    /**
     * The page follows task pushes and missed some: the app returned to the foreground or the
     * realtime socket reconnected. A silent (Background) forced reload that keeps the tasks on
     * screen and joins a load already in flight.
     */
    data object CatchUp : SharedTasksRouteIntent

    /**
     * Registers or updates store-owned freshness catch-up observation for a mounted Tasks surface
     * (#wg-mobile-feedback:#274 Phase 3). Pair with [StopObservingFreshness] on dispose.
     */
    /** Silent pull-to-refresh release (#proj-mobile:#512): shares [RaftFreshnessGate] 10 s debounce. */
    data object SilentPull : SharedTasksRouteIntent
    data class ObserveFreshness(val token: Any, val serverId: String?, val visible: Boolean) : SharedTasksRouteIntent

    /** Unregisters freshness catch-up observation when the surface disposes. */
    data class StopObservingFreshness(val token: Any) : SharedTasksRouteIntent
    data class SelectFilter(val status: TaskStatus?) : SharedTasksRouteIntent
    /** [reason]: a move into Backlog says what would bring the task back (optional, slock #12962). */
    data class UpdateStatus(val task: TaskSummary, val status: TaskStatus, val reason: String? = null) : SharedTasksRouteIntent

    /** Assign (or, with `assignee == null`, unassign) a task, with an optional handoff [reason] and suggested [answers]. */
    data class AssignTask(
        val task: TaskSummary,
        val assignee: MemberProfile?,
        val reason: String? = null,
        val answers: List<String> = emptyList(),
    ) : SharedTasksRouteIntent
    data class ApplyTaskStatus(val taskId: String, val status: TaskStatus) : SharedTasksRouteIntent
    data class ApplyTaskUpdate(val task: TaskSummary) : SharedTasksRouteIntent
    data object ClearNavigationError : SharedTasksRouteIntent
    /** Pagination (task #345): follow the server cursor for the current filter. */
    data object LoadMore : SharedTasksRouteIntent
    /** Per-status pagination (task #363): follow ONE status column's cursor. */
    data class LoadMoreStatus(val status: TaskStatus) : SharedTasksRouteIntent
    /** The per-status Board became the active view: seed each column's first page
     *  on the next completed load. List mode never dispatches this, so the #345
     *  global path issues no extra requests. */
    data object EnterBoard : SharedTasksRouteIntent
    data class SeedContent(val snapshot: TaskSnapshot) : SharedTasksRouteIntent

    /**
     * Channel-scoped task creation. The host is responsible for providing the
     * [ChannelId] context — the server-wide tasks screen has no implicit channel and
     * does not expose a create CTA, so this intent is only ever dispatched from a
     * channel-mode panel.
     */
    data class CreateTasks(
        val channelId: ChannelId,
        val titles: List<String>,
        /** Task v2 Create Task's Status (slock #12963); null sends none (the server's default). */
        val status: TaskStatus? = null,
    ) : SharedTasksRouteIntent

    /** Tasks v2 bulk selection (web `useTaskSelection`, slock #13852). */
    data class ToggleTaskSelection(val taskId: String) : SharedTasksRouteIntent
    data class SelectTasks(val taskIds: Set<String>) : SharedTasksRouteIntent
    data object ClearTaskSelection : SharedTasksRouteIntent
    data class PruneTaskSelection(val availableTaskIds: Set<String>) : SharedTasksRouteIntent
}

enum class SharedTasksOperation {
    Load,
    UpdateStatus,
    AssignTask,
    CreateTasks,
}

sealed interface SharedTasksEvent {
    /**
     * Claims this event's one haptic (#proj-mobile #467): true for the first caller, false for every
     * later one. [SharedTasksViewModel.uiEvents] is a broadcast that several surfaces collect at once
     * (a thread beside the Tasks page, a task conversation's head), so each collector may ask and
     * only one plays it.
     */
    fun claimHaptic(): Boolean

    /**
     * The person's own status change (an [SharedTasksRouteIntent.UpdateStatus] they made: a status
     * menu or any completion control) was just applied to the list, before the server answers; a
     * refusal reverts it with [OperationFailed]. Realtime changes (someone else's, or this person's
     * own echoed back) never emit it. The page's haptics play here (#proj-mobile #467): Done ticks.
     * Its own instance per change, never equal to another's.
     */
    class StatusApplied(
        val taskId: String,
        val status: TaskStatus,
    ) : SharedTasksEvent {
        private val hapticClaimed = atomic(false)

        override fun claimHaptic(): Boolean = hapticClaimed.compareAndSet(false, true)
    }

    data class OperationFailed(
        val code: String,
        val traceId: String? = null,
        val serverMessage: String? = null,
        val serverCode: String? = null,
        val operation: SharedTasksOperation? = null,
    ) : SharedTasksEvent {
        private val hapticClaimed = atomic(false)

        override fun claimHaptic(): Boolean = hapticClaimed.compareAndSet(false, true)
    }
}

@RaftCoreInternalApi fun SharedTasksEvent.OperationFailed.toScreenError(): ScreenError =
    ScreenError(
        code = code,
        retryable = false,
        serverMessage = serverMessage,
        serverCode = serverCode,
        traceId = traceId,
    )

@RaftCoreInternalApi fun SharedTasksEvent.OperationFailed.isStatusFailure(): Boolean =
    operation == SharedTasksOperation.UpdateStatus || (operation == null && code.startsWith("tasks_status"))

@RaftCoreInternalApi fun SharedTasksEvent.OperationFailed.isAssignFailure(): Boolean =
    operation == SharedTasksOperation.AssignTask || (operation == null && code.startsWith("tasks_assign"))

sealed interface TasksPresentationIntent {
    data class SetChannelSelectorExpanded(val expanded: Boolean) : TasksPresentationIntent
    data class ToggleChannel(val channelName: String) : TasksPresentationIntent
    data object ClearChannels : TasksPresentationIntent
    data class SelectMode(val mode: TasksViewMode) : TasksPresentationIntent
    data class PruneUnavailableChannels(val availableChannels: Set<String>) : TasksPresentationIntent
    data class RenameChannel(val oldName: String, val newName: String) : TasksPresentationIntent
    data class ToggleStatusCollapsed(val status: TaskStatus) : TasksPresentationIntent
    data class ToggleCreator(val memberId: String) : TasksPresentationIntent
    data object ClearCreators : TasksPresentationIntent
    data class PruneUnavailableCreators(val availableMemberIds: Set<String>) : TasksPresentationIntent
    data class ToggleAssignee(val memberId: String) : TasksPresentationIntent
    data object ClearAssignees : TasksPresentationIntent
    data class PruneUnavailableAssignees(val availableMemberIds: Set<String>) : TasksPresentationIntent
    data class SetOpenFilter(val filterId: String?) : TasksPresentationIntent
    data class SetChannelSearch(val text: String) : TasksPresentationIntent
    data class SetCreatorSearch(val text: String) : TasksPresentationIntent
    data class SetAssigneeSearch(val text: String) : TasksPresentationIntent
    data class SelectChannelScope(val scope: ChannelTasksScope) : TasksPresentationIntent
    data object ClearAllFilters : TasksPresentationIntent
}

@RaftCoreInternalApi class SharedTasksViewModel(
    authStore: RaftAuthSessionStore,
    dataSource: SharedTasksDataSource,
    private val scope: SharedTasksScope = SharedTasksScope.Server,
    private val sharedTasksDataStore: SharedTasksDataStore? = null,
    private val diagnosticsLogger: (String) -> Unit = {},
    private val staleWindowMs: Long = 15_000L,
    private val runtimeScopeOverride: CoroutineScope? = null,
    /** Where the Tasks page keeps its scope and sort (server scope); null keeps them for the session only. */
    private val queryPreferences: TasksPageQueryPreferenceRepository? = null,
    private val useCase: SharedTasksUseCase =
        SharedTasksUseCase(
            authStore = authStore,
            repository = SharedTasksDataRepository(remoteDataSource = dataSource),
            scope = scope
        ),
    /** Process-wide freshness signal owned by this ViewModel when surfaces observe (#wg-mobile-feedback:#274). */
    private val freshness: Flow<RaftFreshnessEvent> = RaftFreshnessSignal.events,
    private val freshnessNowMillis: () -> Long = ::raftForegroundGateNowMillis,
    private val freshnessLiveConnectionToken: (serverId: String) -> Long? = RaftRealtimeConnectionCauses::liveConnectionToken,
    private val freshnessHandlesForeground: Boolean = scope != SharedTasksScope.Server,
) : ViewModel(),
    SharedStateHolder<TasksUiState, SharedTasksRouteIntent, SharedTasksEvent> {
    private val runtimeScope: CoroutineScope
        get() = runtimeScopeOverride ?: viewModelScope

    private val store by lazy {
        SharedTasksStore(scope = runtimeScope)
    }
    private val events = MviEffectEmitter<SharedTasksEvent>()

    // Pure dependencies of the Tasks page's query store, kept from the constructor.
    private val queryRepository: SharedTasksRepository = SharedTasksDataRepository(remoteDataSource = dataSource)
    private val queryAuthStore: RaftAuthSessionStore = authStore
    private var queryProjectionObserveJob: Job? = null
    private var queryProjectionObservedServerId: String? = null

    private fun ensureQueryProjectionObserved(query: SharedTasksQueryStore, serverId: ServerId) {
        val sharedStore = sharedTasksDataStore ?: return
        val normalizedServerId = serverId.value.trim().takeIf(String::isNotEmpty) ?: return
        if (queryProjectionObservedServerId == normalizedServerId && queryProjectionObserveJob?.isActive == true) {
            return
        }
        queryProjectionObservedServerId = normalizedServerId
        queryProjectionObserveJob?.cancel()
        queryProjectionObserveJob =
            runtimeScope.launch {
                var sawNonEmptyProjection = false
                sharedStore.projectionFlow(normalizedServerId, SharedTasksScope.Server).collect { slice ->
                    if (slice.tasks.isEmpty() && !sawNonEmptyProjection && slice.status != SharedTasksDataStoreStatus.Loaded) return@collect
                    if (slice.tasks.isNotEmpty()) sawNonEmptyProjection = true
                    val tasksState = store.state.value
                    query.onProjection(slice.tasks, bulk = tasksState.refreshing || tasksState.loadingMore)
                }
            }
    }

    private val queryStoreDelegate = lazy {
        lateinit var queryRef: SharedTasksQueryStore
        SharedTasksQueryStore(
            scope = runtimeScope,
            repository = queryRepository,
            serverId = { useCase.currentServerId() },
            viewerId = { queryAuthStore.readSession()?.user?.id },
            preferences = queryPreferences,
            // The page's rows join the shared projection, so status, assignee, hydration and
            // read-receipt writes find them and propagate back to the query store (#proj-mobile:#576).
            onPageRows = { serverId, rows ->
                // One fold and one projection emission per page.
                sharedTasksDataStore?.upsertTasksForCurrentServer(serverId.value, rows)
                ensureQueryProjectionObserved(queryRef, serverId)
            },
            diagnosticsLogger = diagnosticsLogger,
        ).also { query ->
            queryRef = query
            // Live changes reach the page through the shared projection (even while Server scope
            // status is Partial because query mode owns pagination instead of SharedTasksViewModel.load).
            if (sharedTasksDataStore != null) {
                runtimeScope.launch {
                    useCase.currentServerId()?.let { serverId ->
                        ensureQueryProjectionObserved(query, serverId)
                    }
                }
            } else {
                runtimeScope.launch {
                    store.state.collect { tasksState ->
                        val tasks = (tasksState.loadState as? ScreenLoadState.Content)?.data?.tasks ?: return@collect
                        query.onProjection(tasks, bulk = tasksState.refreshing || tasksState.loadingMore)
                    }
                }
            }
        }
    }

    /**
     * The Tasks page's server-side query (Mine / All, search, status, sort; [SharedTasksQueryStore]).
     * Server scope only: a channel's Tasks keeps its own list. Created on first use, after composition.
     */
    val queryStore: SharedTasksQueryStore?
        get() = if (scope == SharedTasksScope.Server) queryStoreDelegate.value else null

    override val uiState: StateFlow<TasksUiState>
        get() = store.state

    override val uiEvents: Flow<SharedTasksEvent>
        get() = events.effects

    val state: StateFlow<TasksUiState>
        get() = uiState

    private var loadJob: Job? = null
    private var loadJobPriority: DataRequestPriority? = null
    private var observeJob: Job? = null
    private val mutationJobsLock = SynchronizedObject()
    private val statusJobsByTaskKey: MutableMap<String, Job> = LinkedHashMap()
    private val assignJobsByTaskKey: MutableMap<String, Job> = LinkedHashMap()

    private fun taskMutationJobKey(taskId: TaskId): String =
        taskId.value.trim()

    private fun cancelAllTaskMutationJobs() {
        val jobs =
            synchronized(mutationJobsLock) {
                val active = statusJobsByTaskKey.values.toList() + assignJobsByTaskKey.values.toList()
                statusJobsByTaskKey.clear()
                assignJobsByTaskKey.clear()
                active
            }
        jobs.forEach { it.cancel() }
    }
    private var lastRefreshCompletedAt: TimeMark? = null
    private var canonicalRefetchRequested = false

    private data class FreshnessObserver(val serverId: String?, val visible: Boolean)
    private val freshnessObservers = LinkedHashMap<Any, FreshnessObserver>()
    private val freshnessGate =
        RaftFreshnessGate(
            foreground = freshnessHandlesForeground,
            nowMillis = freshnessNowMillis,
            trackOutcome = true,
            liveConnectionToken = freshnessLiveConnectionToken,
        )
    private var freshnessObserveJob: Job? = null
    private var freshnessCatchUpInFlight = false

    private var createJob: Job? = null

    private var loadMoreJob: Job? = null

    /** Single-flight gate for Tasks v2 bulk actions (web `TasksPage.tsx` `batchRunningRef`). */
    private val batchInFlight = atomic(false)

    /** Per-status single-flight (task #363): one in-flight page per status column,
     *  mirroring the global [loadMoreJob] gate. Columns never block each other. */
    private val statusLoadJobs = mutableMapOf<TaskStatus, Job>()
    /** Single-flight for the per-status cursor seed (task #363). */
    private var statusSeedJob: Job? = null
    /**
     * Set by the Board entering; consumed by the next completed load (task #363).
     * Atomic read-and-clear: [dispatch] (EnterBoard) and the load coroutine may run
     * on different threads, and a plain check-then-clear let BOTH observe `true`
     * and seed every column twice (duplicate first-page requests).
     */
    private val seedStatusPagesOnNext = atomic(false)

    /** Claims a pending Board seed; true for exactly one caller per arm. */
    private fun consumeBoardSeedRequest(): Boolean =
        seedStatusPagesOnNext.compareAndSet(expect = true, update = false)

    /**
     * Follow the server cursor for one more page (task #345). Single-flight and
     * fail-open: a transient failure keeps what is loaded; an invalid cursor
     * drops the cursor so the next entry refreshes from the head.
     */
    private fun loadMore() {
        val current = state.value
        val cursor = current.nextCursor
        // Server scope only: the paginated server read is the server Tasks panel.
        if (scope != SharedTasksScope.Server || !current.hasMore || cursor == null || loadMoreJob?.isActive == true) {
            return
        }
        loadMoreJob =
            runtimeScope.launch {
                diagnosticsLogger("tasks_load_more_start filter=${current.selectedFilter?.name.orEmpty()}")
                // Fence the request against a server switch: capture the request
                // server identity BEFORE the read, and re-verify it AFTER the
                // response. Without this, a page fetched from server A can be
                // folded into server B's store if the user switches mid-request,
                // polluting B's projection with A's rows.
                val requestServerId = useCase.currentServerId()?.value
                // Owner fence: the store is bound to an owner identity (server +
                // API base + principal). A same-server logout/login must also
                // discard an in-flight page, not just a server switch.
                val requestOwner = sharedTasksDataStore?.currentOwnerSnapshot()
                store.accept(SharedTasksIntent.LoadMore)
                val page = useCase.loadServerTasksPage(limit = TASKS_SERVER_PAGE_LIMIT, cursor = cursor)
                val currentServerId = useCase.currentServerId()?.value
                val currentOwner = sharedTasksDataStore?.currentOwnerSnapshot()
                val serverStillCurrent = tasksPageServerStillCurrent(requestServerId, currentServerId)
                // Fence on identity AND generation: an identity-only fence misses a
                // same-principal logout/login, whose identity string is restored.
                val ownerStillCurrent = tasksPageOwnerSnapshotStillCurrent(requestOwner, currentOwner)
                if (!serverStillCurrent || !ownerStillCurrent || requestServerId == null) {
                    // Server changed while the page was in flight: discard the
                    // page, clear the loading flag, and refresh from the new
                    // server's head.
                    diagnosticsLogger(
                        "tasks_load_more_discard reason=owner_or_server_changed requestServer=${requestServerId.orEmpty()} " +
                            "currentServer=${currentServerId.orEmpty()} ownerChanged=${requestOwner?.identity != currentOwner?.identity} " +
                            "generationChanged=${requestOwner?.generation != currentOwner?.generation}"
                    )
                    store.accept(SharedTasksIntent.LoadMoreFailed(errorCode = "server_changed", invalidCursor = true))
                    runtimeScope.launch { load(SharedTasksRouteIntent.Refresh) }
                    return@launch
                }
                when (page) {
                    is TasksPageResult.Page -> {
                        // In the shared-store server scope the authoritative source
                        // is the shared store's projection: fold each page row in
                        // first, so the long-lived projectionFlow includes it and
                        // other Tasks consumers see it. Appending only to the
                        // ViewModel's private state would be overwritten by the
                        // next projection emission and lost.
                        val sharedStore = sharedTasksDataStore
                        val sharedServerId = requestServerId
                        if (sharedStore != null) {
                            page.tasks.forEach { task ->
                                sharedStore.upsertTaskForCurrentServer(sharedServerId, task)
                            }
                            store.accept(
                                SharedTasksIntent.LoadMoreSucceeded(
                                    tasks = page.tasks,
                                    nextCursor = page.nextCursor,
                                    selectedFilter = state.value.selectedFilter
                                )
                            )
                        } else {
                            store.accept(
                                SharedTasksIntent.LoadMoreSucceeded(
                                    tasks = page.tasks,
                                    nextCursor = page.nextCursor,
                                    selectedFilter = state.value.selectedFilter
                                )
                            )
                        }
                    }
                    TasksPageResult.InvalidCursor ->
                        store.accept(SharedTasksIntent.LoadMoreFailed(errorCode = "invalid_cursor", invalidCursor = true))
                    is TasksPageResult.Error ->
                        store.accept(SharedTasksIntent.LoadMoreFailed(errorCode = page.code))
                }
            }
    }

    /**
     * Follow ONE status column's cursor for one more page (task #363). Mirrors
     * [loadMore] exactly — same owner/server fence, same fail-open semantics —
     * but is scoped to a single status: it reads/writes only `statusPages[status]`
     * and its own single-flight job, so concurrent columns cannot interfere and a
     * stale page from one column can never advance another's cursor.
     */
    private fun loadMoreStatus(status: TaskStatus) {
        val current = state.value
        val page = current.statusPages[status] ?: TasksStatusPageState()
        val cursor = page.nextCursor
        if (scope != SharedTasksScope.Server || !page.hasMore || cursor == null ||
            page.loadingMore || statusLoadJobs[status]?.isActive == true
        ) {
            return
        }
        statusLoadJobs[status] =
            runtimeScope.launch {
                diagnosticsLogger("tasks_load_more_status_start status=${status.name}")
                val requestServerId = useCase.currentServerId()?.value
                val requestOwner = sharedTasksDataStore?.currentOwnerSnapshot()
                store.accept(SharedTasksIntent.LoadMoreStatus(status))
                val result = useCase.loadServerTasksPage(
                    limit = TASKS_SERVER_PAGE_LIMIT,
                    cursor = cursor,
                    // The server filter uses the WIRE value (snake_case), not the
                    // enum name -- `InProgress` is not a valid server filter.
                    status = status.toWireValue()
                )
                val currentServerId = useCase.currentServerId()?.value
                val currentOwner = sharedTasksDataStore?.currentOwnerSnapshot()
                val serverStillCurrent = tasksPageServerStillCurrent(requestServerId, currentServerId)
                val ownerStillCurrent = tasksPageOwnerSnapshotStillCurrent(requestOwner, currentOwner)
                if (!serverStillCurrent || !ownerStillCurrent || requestServerId == null) {
                    diagnosticsLogger(
                        "tasks_load_more_status_discard status=${status.name} reason=owner_or_server_changed"
                    )
                    store.accept(
                        SharedTasksIntent.LoadMoreStatusFailed(
                            status = status,
                            errorCode = "server_changed",
                            invalidCursor = true
                        )
                    )
                    return@launch
                }
                when (result) {
                    is TasksPageResult.Page -> {
                        sharedTasksDataStore?.let { sharedStore ->
                            result.tasks.forEach { task ->
                                sharedStore.upsertTaskForCurrentServer(requestServerId, task)
                            }
                        }
                        store.accept(
                            SharedTasksIntent.LoadMoreStatusSucceeded(
                                status = status,
                                tasks = result.tasks,
                                nextCursor = result.nextCursor
                            )
                        )
                    }
                    TasksPageResult.InvalidCursor ->
                        store.accept(
                            SharedTasksIntent.LoadMoreStatusFailed(
                                status = status,
                                errorCode = "invalid_cursor",
                                invalidCursor = true
                            )
                        )
                    is TasksPageResult.Error ->
                        store.accept(
                            SharedTasksIntent.LoadMoreStatusFailed(status = status, errorCode = result.code)
                        )
                }
            }
    }

    /**
     * The statuses a Board seeds: EVERY column it renders, including one whose
     * first page is empty (@LoveArk). Seeding only the statuses present in the
     * loaded rows would leave an empty column with no page state, and its
     * sentinel would then fall back to the GLOBAL cursor — neither per-status nor
     * safe.
     */
    private fun boardSeedStatuses(): List<TaskStatus> =
        state.value.availableFilters.ifEmpty { TaskStatus.known }

    /**
     * The servers this store has seen a backlog task on (in a loaded page or a realtime patch folded
     * into its content). Only there does the Board ask for the Backlog column's own page: a server
     * without backlog (before slock #12962) answers 400 to `status=backlog`, so until one shows up
     * the collapsed Backlog column renders from the tasks already loaded, with no request of its own.
     */
    private val backlogSeenServerIds = mutableSetOf<String>()

    /**
     * Seed every board column's own cursor (task #363). Called after a load that
     * used the per-status walk: the initial page for a column is what tells the
     * store whether that column has more pages at all — without it, a column's
     * first `onReachedEnd` would have no cursor to advance (and a column whose
     * first page is short must never fire).
     *
     * One page per status, sequential (cheap: the seed runs once per load, and
     * the columns are few). Any failure simply leaves that column unpublished
     * (hasMore=false) — fail-closed, matching the global path's behaviour.
     */
    private fun seedStatusPages(candidateStatuses: List<TaskStatus>) {
        if (scope != SharedTasksScope.Server || candidateStatuses.isEmpty()) return
        statusSeedJob?.cancel()
        statusSeedJob =
            runtimeScope.launch {
                val requestServerId = useCase.currentServerId()?.value ?: return@launch
                val requestOwner = sharedTasksDataStore?.currentOwnerSnapshot()
                val loadedTasks = (state.value.loadState as? ScreenLoadState.Content)?.data?.tasks.orEmpty()
                if (loadedTasks.any { it.status == TaskStatus.Backlog }) backlogSeenServerIds += requestServerId
                val statuses = tasksBoardSeedStatuses(candidateStatuses, backlogSeen = requestServerId in backlogSeenServerIds)
                for (status in statuses) {
                    val result = useCase.loadServerTasksPage(
                        limit = TASKS_SERVER_PAGE_LIMIT,
                        cursor = null,
                        status = status.toWireValue()
                    )
                    // Fence each seed like any other page: a server/owner change
                    // while seeding must not publish a stale column cursor.
                    val currentServerId = useCase.currentServerId()?.value
                    val currentOwner = sharedTasksDataStore?.currentOwnerSnapshot()
                    if (!tasksPageServerStillCurrent(requestServerId, currentServerId) ||
                        !tasksPageOwnerSnapshotStillCurrent(requestOwner, currentOwner)
                    ) {
                        return@launch
                    }
                    if (result is TasksPageResult.Page) {
                        // Fold the first page's rows into the shared projection
                        // (same as a page append) so they are visible and other
                        // Tasks consumers see them, then land rows+cursor.
                        sharedTasksDataStore?.let { sharedStore ->
                            result.tasks.forEach { task ->
                                sharedStore.upsertTaskForCurrentServer(requestServerId, task)
                            }
                        }
                        store.accept(
                            SharedTasksIntent.SeedStatusPage(
                                status = status,
                                tasks = result.tasks,
                                nextCursor = result.nextCursor
                            )
                        )
                    }
                }
            }
    }

    override fun dispatch(action: SharedTasksRouteIntent) {
        // A pull or a catch-up after a gap reads the page's query again too.
        if ((action == SharedTasksRouteIntent.Refresh || action == SharedTasksRouteIntent.CatchUp) && queryStoreDelegate.isInitialized()) {
            queryStoreDelegate.value.dispatch(TasksQueryIntent.Refresh)
        }
        when (action) {
            SharedTasksRouteIntent.Start,
            SharedTasksRouteIntent.StartBackground,
            SharedTasksRouteIntent.Refresh,
            SharedTasksRouteIntent.CatchUp,
            is SharedTasksRouteIntent.SelectFilter ->
                load(action)
            is SharedTasksRouteIntent.ObserveFreshness ->
                observeFreshness(action.token, action.serverId, action.visible)
            is SharedTasksRouteIntent.StopObservingFreshness ->
                stopObservingFreshness(action.token)
            SharedTasksRouteIntent.SilentPull ->
                silentPull()
            is SharedTasksRouteIntent.UpdateStatus -> {
                if (rejectAgainstStandIn("status", action.task.id.value)) return
                val skipReason = state.value.taskStatusUpdateSkipReason(action.task, action.status)
                if (skipReason != null) {
                    diagnosticsLogger(
                        "tasks_status_update_skip reason=${skipReason.logValue} " +
                            "taskId=${action.task.id.value} taskStatus=${action.task.status.name} " +
                            "requestedStatus=${action.status.name}"
                    )
                    return
                }
                val jobKey = taskMutationJobKey(action.task.id)
                val previousJob = synchronized(mutationJobsLock) { statusJobsByTaskKey.remove(jobKey) }
                previousJob?.cancel()
                val launched =
                    runtimeScope.launch(start = CoroutineStart.LAZY) {
                        try {
                            previousJob?.join()
                            val baseTask =
                                if (previousJob != null) {
                                    state.value.currentTaskSummary(action.task.id.value) ?: action.task
                                } else {
                                    action.task
                                }
                            ensureQueryRowInProjection(baseTask)
                            updateStatus(baseTask, action.status, action.reason)
                        } finally {
                            val self = coroutineContext[Job]
                            synchronized(mutationJobsLock) {
                                if (statusJobsByTaskKey[jobKey] === self) {
                                    statusJobsByTaskKey.remove(jobKey)
                                }
                            }
                        }
                    }
                synchronized(mutationJobsLock) {
                    statusJobsByTaskKey[jobKey] = launched
                }
                launched.start()
            }
            is SharedTasksRouteIntent.AssignTask -> {
                if (rejectAgainstStandIn("assign", action.task.id.value)) return
                val skipReason = state.value.taskAssignUpdateSkipReason(action.task, action.assignee)
                if (skipReason != null) {
                    diagnosticsLogger(
                        "tasks_assign_update_skip reason=${skipReason.logValue} " +
                            "taskId=${action.task.id.value} requestedAssignee=${action.assignee?.id?.value ?: "null"}"
                    )
                    return
                }
                val jobKey = taskMutationJobKey(action.task.id)
                val previousJob = synchronized(mutationJobsLock) { assignJobsByTaskKey.remove(jobKey) }
                previousJob?.cancel()
                val launched =
                    runtimeScope.launch(start = CoroutineStart.LAZY) {
                        try {
                            previousJob?.join()
                            val baseTask =
                                if (previousJob != null) {
                                    state.value.currentTaskSummary(action.task.id.value) ?: action.task
                                } else {
                                    action.task
                                }
                            ensureQueryRowInProjection(baseTask)
                            assignTask(baseTask, action.assignee, action.reason, action.answers)
                        } finally {
                            val self = coroutineContext[Job]
                            synchronized(mutationJobsLock) {
                                if (assignJobsByTaskKey[jobKey] === self) {
                                    assignJobsByTaskKey.remove(jobKey)
                                }
                            }
                        }
                    }
                synchronized(mutationJobsLock) {
                    assignJobsByTaskKey[jobKey] = launched
                }
                launched.start()
            }
            is SharedTasksRouteIntent.ApplyTaskStatus -> {
                store.accept(SharedTasksIntent.UpdateTaskStatus(action.taskId, action.status))
            }
            is SharedTasksRouteIntent.ApplyTaskUpdate -> {
                if (store.accept(SharedTasksIntent.TaskStatusUpdateSucceeded(action.task))) {
                    runtimeScope.launch {
                        publishSharedTaskUpdate(action.task, "external_task_update")
                    }
                }
            }
            is SharedTasksRouteIntent.CreateTasks -> {
                if (rejectAgainstStandIn("create", null)) return
                val cleanedTitles = action.titles.map { it.trim() }.filter { it.isNotBlank() }
                if (cleanedTitles.isEmpty()) return
                val operation =
                    TasksCreateOperationId(
                        attempt = state.value.createAttempt + 1L,
                        channelId = action.channelId
                    )
                createJob?.cancel()
                store.accept(SharedTasksIntent.CreateTasksStarted(operation))
                createJob =
                    runtimeScope.launch {
                        createTasks(operation, cleanedTitles, action.status)
                    }
            }
            SharedTasksRouteIntent.ClearNavigationError ->
                store.dispatch(SharedTasksIntent.NavigationFailed(null))
            SharedTasksRouteIntent.LoadMore ->
                loadMore()
            is SharedTasksRouteIntent.LoadMoreStatus ->
                loadMoreStatus(action.status)
            SharedTasksRouteIntent.EnterBoard -> {
                seedStatusPagesOnNext.value = true
                // If content is already loaded (Board toggled after a List load),
                // seed now instead of waiting for an unrelated refresh.
                // Not on the stored stand-in: the columns seed after the network answer replaces it.
                val seedNow = state.value.hasCompletedTasksSnapshot() && !state.value.standIn
                diagnosticsLogger("tasks_board_enter seedNow=$seedNow")
                // A load completing concurrently may already have claimed the seed.
                if (seedNow && consumeBoardSeedRequest()) {
                    seedStatusPages(boardSeedStatuses())
                }
            }
            is SharedTasksRouteIntent.SeedContent -> {
                if (store.accept(SharedTasksIntent.SeedContent(action.snapshot, state.value.selectedFilter))) {
                    runtimeScope.launch {
                        action.snapshot.tasks.forEach { task ->
                            publishSharedTaskUpdate(task, "seed")
                        }
                    }
                }
            }
            is SharedTasksRouteIntent.ToggleTaskSelection -> {
                store.accept(SharedTasksIntent.ToggleTaskSelection(action.taskId))
            }
            is SharedTasksRouteIntent.SelectTasks -> {
                store.accept(SharedTasksIntent.SelectTasks(action.taskIds))
            }
            SharedTasksRouteIntent.ClearTaskSelection -> {
                store.accept(SharedTasksIntent.ClearTaskSelection)
            }
            is SharedTasksRouteIntent.PruneTaskSelection -> {
                store.accept(SharedTasksIntent.PruneTaskSelection(action.availableTaskIds))
            }
        }
    }

    /**
     * A row the page's query listed may be one the projection does not hold (a later page, or a
     * projection read since): it joins first, so the write finds its task. Stale or conflicting
     * rows are refused by the projection's own revision gate.
     */
    private suspend fun ensureQueryRowInProjection(task: TaskSummary) {
        if (!queryStoreDelegate.isInitialized() || state.value.currentTaskSummary(task.id.value) != null) return
        val sharedStore = sharedTasksDataStore ?: return
        val serverId = useCase.currentServerId()?.value ?: return
        sharedStore.upsertTaskForCurrentServer(serverId, task)
    }

    /** A mutation against the stored stand-in (not yet confirmed by the network) is not sent. */
    private fun rejectAgainstStandIn(action: String, taskId: String?): Boolean {
        if (!state.value.standIn) return false
        diagnosticsLogger("tasks_${action}_update_skip reason=offline_stand_in taskId=${taskId.orEmpty()}")
        return true
    }

    /**
     * Cold / offline open: the stored copy of this list (unfiltered only) as a read-only stand-in while the
     * network answers. Nothing stored, or something already shown: nothing happens.
     */
    private suspend fun seedStoredStandIn(selectedFilter: TaskStatus?) {
        if (selectedFilter != null || state.value.hasCompletedTasksSnapshot()) return
        val sharedStore = sharedTasksDataStore ?: return
        val lists = sharedStore.offlineLists ?: return
        val owner = TasksOfflineOwner.fromOwnerIdentity(sharedStore.currentOwnerIdentity()) ?: return
        val serverId = useCase.currentServerId()?.value ?: return
        val stored = lists.read(owner, serverId, scope) ?: return
        if (store.accept(SharedTasksIntent.SeedStoredStandIn(stored.toSnapshot()))) {
            diagnosticsLogger("tasks_offline_stand_in serverId=$serverId tasks=${stored.tasks.size}")
        }
    }

    /**
     * The network says the list is empty or gone for this account: its stored copy goes too. Lost permission
     * also takes the list out of the shared store (it is no fact any more), so the offline mirror cannot
     * store it again from a later realtime patch.
     */
    private suspend fun dropStoredList(result: DataResult<TaskSnapshot>, selectedFilter: TaskStatus?) {
        if (selectedFilter != null) return
        if (result !is DataResult.Empty && result !is DataResult.NoPermission) return
        val sharedStore = sharedTasksDataStore ?: return
        val lists = sharedStore.offlineLists ?: return
        val owner = TasksOfflineOwner.fromOwnerIdentity(sharedStore.currentOwnerIdentity()) ?: return
        val serverId = useCase.currentServerId()?.value ?: return
        if (result is DataResult.NoPermission) sharedStore.dropList(serverId, scope)
        lists.remove(owner, serverId, scope)
    }

    fun applyRealtimeTaskUpdate(serverId: String, task: TaskSummary) {
        runtimeScope.launch {
            val currentServerId = useCase.currentServerId()?.value
            if (currentServerId != serverId) {
                diagnosticsLogger(
                    "tasks_realtime_reject reason=server_changed taskId=${task.id.value} " +
                        "eventServerId=$serverId currentServerId=${currentServerId.orEmpty()}"
                )
                return@launch
            }
            val sharedStore = sharedTasksDataStore
            if (sharedStore == null) {
                freshnessGate.noteRealtimeSync()
                store.accept(SharedTasksIntent.TaskStatusUpdateSucceeded(task))
                return@launch
            }
            when (sharedStore.upsertTaskForCurrentServer(serverId, task)) {
                SharedTaskFactFoldOutcome.Accepted -> {
                    freshnessGate.noteRealtimeSync()
                    store.accept(SharedTasksIntent.TaskStatusUpdateSucceeded(task))
                }
                SharedTaskFactFoldOutcome.StaleIgnored ->
                    diagnosticsLogger("tasks_realtime_ignore reason=stale taskId=${task.id.value} serverId=$serverId")
                SharedTaskFactFoldOutcome.Conflict ->
                    diagnosticsLogger("tasks_realtime_ignore reason=conflict taskId=${task.id.value} serverId=$serverId")
                null ->
                    diagnosticsLogger("tasks_realtime_reject reason=owner_changed taskId=${task.id.value} serverId=$serverId")
            }
        }
    }

    private fun load(intent: SharedTasksRouteIntent) {
        val selectedFilter =
            when (intent) {
                is SharedTasksRouteIntent.SelectFilter -> intent.status
                else -> state.value.selectedFilter
            }
        val request =
            TasksLoadRequest(
                filter = TaskFilter(statuses = selectedFilter?.let(::setOf) ?: emptySet()),
                priority =
                    if (intent == SharedTasksRouteIntent.StartBackground || intent == SharedTasksRouteIntent.CatchUp) {
                        DataRequestPriority.Background
                    } else {
                        DataRequestPriority.Visible
                    }
            )
        val currentState = state.value
        val hasSnapshot = currentState.hasCompletedTasksSnapshot()
        val reason = intent.tasksRefreshReason()
        val snapshotAgeMs = lastRefreshCompletedAt?.elapsedNow()?.inWholeMilliseconds
        diagnosticsLogger(
            "tasks_screen_enter reason=$reason hasSnapshot=$hasSnapshot " +
                "snapshotAgeMs=${snapshotAgeMs ?: -1L} filter=${selectedFilter?.name.orEmpty()}"
        )
        val forceRefresh = intent == SharedTasksRouteIntent.Refresh || intent == SharedTasksRouteIntent.CatchUp
        val inFlight = loadJob?.isActive == true
        val canUpgradeInFlight = inFlight && request.priority.canUpgradeTasksLoad(loadJobPriority)
        val skipReason =
            tasksRefreshSkipReason(
                inFlight = inFlight && !canUpgradeInFlight,
                hasSnapshot = hasSnapshot,
                snapshotAgeMs = snapshotAgeMs,
                staleWindowMs = staleWindowMs,
                forceRefresh = forceRefresh
            )
        if ((intent == SharedTasksRouteIntent.Start || intent == SharedTasksRouteIntent.StartBackground) && skipReason != null) {
            logTasksRefreshSkip(reason, skipReason, hasSnapshot, snapshotAgeMs, selectedFilter)
            return
        }
        observeTasks(request, selectedFilter)
        when (skipReason) {
            TasksRefreshSkipReason.InFlight -> {
                logTasksRefreshSkip(reason, skipReason, hasSnapshot, snapshotAgeMs, selectedFilter)
                return
            }
            TasksRefreshSkipReason.FreshSnapshot -> {
                logTasksRefreshSkip(reason, skipReason, hasSnapshot, snapshotAgeMs, selectedFilter)
                completeFreshnessCatchUp(succeeded = true)
                return
            }
            null -> Unit
        }
        if (canUpgradeInFlight) {
            diagnosticsLogger(
                "tasks_refresh_upgrade reason=$reason from=${loadJobPriority?.name.orEmpty()} " +
                    "to=${request.priority.name} hasSnapshot=$hasSnapshot filter=${selectedFilter?.name.orEmpty()}"
            )
            loadJob?.cancel()
        }
        if (!(intent == SharedTasksRouteIntent.CatchUp && hasSnapshot)) {
            store.accept(SharedTasksIntent.StartLoading(selectedFilter))
        }
        loadJobPriority = request.priority
        lateinit var launched: Job
        launched =
            runtimeScope.launch(start = CoroutineStart.LAZY) {
                var succeeded = false
                var completedNormally = false
                try {
                    seedStoredStandIn(selectedFilter)
                    succeeded =
                        refreshTasks(
                            request = request,
                            selectedFilter = selectedFilter,
                            reason = reason,
                            mergeResult = forceRefresh || hasSnapshot,
                            forceSharedRefresh = forceRefresh
                        )
                    completedNormally = true
                } finally {
                    if (loadJobPriority == request.priority) {
                        loadJobPriority = null
                    }
                    if (loadJob === launched) {
                        completeFreshnessCatchUp(succeeded = completedNormally && succeeded)
                    }
                }
            }
        loadJob = launched
        launched.start()
    }

    private fun observeFreshness(token: Any, serverId: String?, visible: Boolean) {
        val normalizedServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        val wasVisible = isFreshnessVisible()
        val previousServerId = activeFreshnessServerId()
        freshnessObservers[token] = FreshnessObserver(normalizedServerId, visible)
        if (freshnessObserveJob?.isActive != true) {
            freshnessObserveJob =
                runtimeScope.launch {
                    freshness.collect { event ->
                        onFreshnessEvent(event)
                    }
                }
        }
        val nextServerId = activeFreshnessServerId()
        if (previousServerId != null && nextServerId != previousServerId && !freshnessCatchUpInFlight) {
            freshnessGate.reset()
        }
        if (!wasVisible && isFreshnessVisible() && nextServerId != null) {
            freshnessGate.onVisibilityChanged(visible = true, serverId = nextServerId)?.let {
                startFreshnessCatchUp()
            }
        }
    }

    private fun stopObservingFreshness(token: Any) {
        freshnessObservers.remove(token)
        if (freshnessObservers.isEmpty()) {
            freshnessObserveJob?.cancel()
            freshnessObserveJob = null
            if (!freshnessCatchUpInFlight) {
                freshnessGate.reset()
            }
        }
    }

    private fun activeFreshnessServerId(): String? =
        freshnessObservers.values.lastOrNull { it.visible && !it.serverId.isNullOrBlank() }?.serverId
            ?: freshnessObservers.values.lastOrNull { !it.serverId.isNullOrBlank() }?.serverId

    private fun isFreshnessVisible(): Boolean =
        freshnessObservers.values.any { it.visible }

    private fun silentPull() {
        val serverId = activeFreshnessServerId()
        if (freshnessGate.tryStartSilentPull(serverId)) {
            startFreshnessCatchUp()
        }
    }

    private fun onFreshnessEvent(event: RaftFreshnessEvent) {
        if (freshnessObservers.isEmpty()) return
        val serverId = activeFreshnessServerId() ?: return
        freshnessGate.onEvent(event, serverId, visible = isFreshnessVisible()) ?: return
        startFreshnessCatchUp()
    }

    private fun startFreshnessCatchUp() {
        freshnessCatchUpInFlight = true
        dispatch(SharedTasksRouteIntent.CatchUp)
    }

    private fun completeFreshnessCatchUp(succeeded: Boolean) {
        if (!freshnessCatchUpInFlight) return
        freshnessCatchUpInFlight = false
        val followUp = freshnessGate.onCatchUpCompleted(succeeded = succeeded, visible = isFreshnessVisible())
        if (freshnessObservers.isEmpty()) {
            freshnessGate.reset()
            return
        }
        if (followUp != null) {
            startFreshnessCatchUp()
        }
    }

    private suspend fun refreshTasks(
        request: TasksLoadRequest,
        selectedFilter: TaskStatus?,
        reason: String,
        mergeResult: Boolean,
        forceSharedRefresh: Boolean
    ): Boolean {
        val startedAt = TimeSource.Monotonic.markNow()
        diagnosticsLogger(
            "tasks_refresh_start reason=$reason filter=${selectedFilter?.name.orEmpty()} " +
                "hasSnapshot=${state.value.hasCompletedTasksSnapshot()} priority=${request.priority.name}"
        )
        try {
            val sharedStore = sharedTasksDataStore
            val sharedServerId =
                if (sharedStore != null && request.filter.statuses.isEmpty()) {
                    useCase.currentServerId()
                } else {
                    null
                }
            val usesSharedSnapshotLoad = sharedStore != null && sharedServerId != null
            // Server Tasks panel reads the paginated summary page (task #345):
            // the legacy unpaginated full read is what produced the ~22.8 MiB
            // response. Use it for the unfiltered server scope only; filtered
            // reads keep the existing (bounded) path.
            // The server Tasks panel reads the paginated summary page (#345):
            // the unpaginated full read produced a ~22.8 MiB response. This
            // applies to BOTH the shared-snapshot path (the real production
            // wiring, always used when sharedTasksDataStore is present) and the
            // direct path — the fetch itself must be paginated, or the panel
            // silently falls back to the full read. Filtered reads keep the
            // existing (bounded) path.
            val usesPaginatedServerRead =
                scope == SharedTasksScope.Server && request.filter.statuses.isEmpty()
            // The fetch may run in a different coroutine (the shared store's
            // deferred snapshot load), so the page cursor is captured through a
            // CompletableDeferred rather than a plain local var.
            val firstPageCursorRef = kotlinx.coroutines.CompletableDeferred<String?>(null)
            val paginatedFetch: suspend () -> DataResult<TaskSnapshot> = {
                when (val page = useCase.loadServerTasksPage(limit = TASKS_SERVER_PAGE_LIMIT, cursor = null)) {
                    is TasksPageResult.Page -> {
                        firstPageCursorRef.complete(page.nextCursor)
                        DataResult.Content(TaskSnapshot(tasks = page.tasks, summaryCounts = page.tasks.summaryCounts()))
                    }
                    TasksPageResult.InvalidCursor -> DataResult.Error(ScreenError(code = "tasks_page_invalid_cursor", retryable = false))
                    is TasksPageResult.Error -> DataResult.Error(ScreenError(code = page.code, retryable = true))
                }
            }
            val result =
                if (sharedStore != null && sharedServerId != null) {
                    sharedStore.loadSnapshot(
                        serverId = sharedServerId.value,
                        scope = scope,
                        forceRefresh = forceSharedRefresh
                    ) {
                        if (usesPaginatedServerRead) paginatedFetch() else useCase.refreshTasks(request)
                    }
                } else if (usesPaginatedServerRead) {
                    paginatedFetch()
                } else {
                    useCase.refreshTasks(request)
                }
            val durationMs = startedAt.elapsedNow().inWholeMilliseconds
            diagnosticsLogger(
                "tasks_refresh_result reason=$reason ${result.tasksDiagnosticsSummary()} durationMs=$durationMs"
            )
            if (result.isCompletedTasksSnapshot()) {
                lastRefreshCompletedAt = TimeSource.Monotonic.markNow()
            }
            if (result is DataResult.Content) {
                if (usesSharedSnapshotLoad) {
                    if (store.accept(SharedTasksIntent.SetResult(result, selectedFilter, endsRefresh = true))) {
                        diagnosticsLogger(
                            "tasks_snapshot_commit source=shared_load_result ${result.tasksDiagnosticsSummary()}"
                        )
                    }
                } else {
                    if (store.accept(SharedTasksIntent.SetResult(result, selectedFilter, endsRefresh = true))) {
                        diagnosticsLogger(
                            "tasks_snapshot_commit source=refresh_result ${result.tasksDiagnosticsSummary()}"
                        )
                    }
                }
                if (usesPaginatedServerRead) {
                    val firstPageCursor = firstPageCursorRef.await()
                    store.accept(
                        SharedTasksIntent.LoadMoreSucceeded(
                            tasks = emptyList(),
                            nextCursor = firstPageCursor,
                            selectedFilter = selectedFilter
                        )
                    )
                    // task #363: per-status seeding is driven by the ACTIVE view
                    // (see SharedTasksRouteIntent.EnterBoard), never by a
                    // construction flag — so List mode cannot seed.
                    if (consumeBoardSeedRequest()) {
                        seedStatusPages(boardSeedStatuses())
                    }
                }
            } else {
                dropStoredList(result, selectedFilter)
                result.failureCodeOrNull()?.let {
                    events.emit(
                        SharedTasksEvent.OperationFailed(
                            code = it,
                            traceId = result.failureTraceIdOrNull(),
                            serverMessage = result.failureServerMessageOrNull(),
                            serverCode = result.failureServerCodeOrNull(),
                            operation = SharedTasksOperation.Load,
                        )
                    )
                }
                store.accept(
                    if (mergeResult || state.value.loadState is ScreenLoadState.Content) {
                        SharedTasksIntent.MergeRefreshResult(result, selectedFilter)
                    } else {
                        SharedTasksIntent.SetResult(result, selectedFilter, endsRefresh = true)
                    }
                )
            }
            return result.isCompletedTasksSnapshot()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            diagnosticsLogger("tasks_refresh_result reason=$reason result=exception code=tasks_network")
            events.emit(SharedTasksEvent.OperationFailed("tasks_network", operation = SharedTasksOperation.Load))
            store.accept(SharedTasksIntent.RefreshFailed("tasks_network"))
            return false
        }
    }

    private suspend fun publishSharedTaskUpdate(
        task: TaskSummary,
        source: String,
        serverId: ServerId? = null
    ) {
        val sharedStore = sharedTasksDataStore ?: return
        val resolvedServerId = serverId ?: useCase.currentServerId() ?: return
        val outcome = sharedStore.upsertTaskForCurrentServer(resolvedServerId.value, task)
        if (outcome == null) {
            diagnosticsLogger(
                "tasks_projection_reject source=$source taskId=${task.id.value} serverId=${resolvedServerId.value}"
            )
            return
        }
        diagnosticsLogger(
            "tasks_projection_upsert source=$source taskId=${task.id.value} status=${task.status.name} " +
                "serverId=${resolvedServerId.value} outcome=${outcome.name}"
        )
    }

    private fun logTasksRefreshSkip(
        reason: String,
        skipReason: TasksRefreshSkipReason,
        hasSnapshot: Boolean,
        snapshotAgeMs: Long?,
        selectedFilter: TaskStatus?
    ) {
        when (skipReason) {
            TasksRefreshSkipReason.InFlight ->
                diagnosticsLogger(
                    "tasks_refresh_skip reason=$reason skip=in_flight hasSnapshot=$hasSnapshot " +
                        "filter=${selectedFilter?.name.orEmpty()}"
                )
            TasksRefreshSkipReason.FreshSnapshot ->
                diagnosticsLogger(
                    "tasks_refresh_skip reason=$reason skip=fresh_snapshot hasSnapshot=true " +
                        "snapshotAgeMs=$snapshotAgeMs filter=${selectedFilter?.name.orEmpty()}"
                )
        }
    }

    private fun observeTasks(request: TasksLoadRequest, selectedFilter: TaskStatus?) {
        observeJob?.cancel()
        observeJob =
            runtimeScope.launch {
                val sharedStore = sharedTasksDataStore
                val serverId = useCase.currentServerId()
                if (sharedStore != null && serverId != null) {
                    sharedStore.projectionFlow(serverId.value, scope).collect { slice ->
                        if (slice.needsCanonicalRefetch) {
                            if (!canonicalRefetchRequested) {
                                canonicalRefetchRequested = true
                                diagnosticsLogger("tasks_canonical_conflict_refetch serverId=${serverId.value}")
                                runtimeScope.launch { load(SharedTasksRouteIntent.Refresh) }
                            }
                            return@collect
                        }
                        canonicalRefetchRequested = false
                        val result = slice.toTasksDataResultOrNull(request.filter) ?: return@collect
                        if (store.accept(SharedTasksIntent.SetResult(result, selectedFilter))) {
                            diagnosticsLogger("tasks_snapshot_commit source=shared_projection ${result.tasksDiagnosticsSummary()}")
                        }
                    }
                } else {
                    useCase.observeTasks(request).collect { result ->
                        if (store.accept(SharedTasksIntent.SetResult(result, selectedFilter))) {
                            diagnosticsLogger("tasks_snapshot_commit source=local_observe ${result.tasksDiagnosticsSummary()}")
                        }
                    }
                }
            }
    }

    private suspend fun updateStatus(task: TaskSummary, status: TaskStatus, reason: String? = null) {
        val skipReason = state.value.taskStatusUpdateSkipReason(task, status)
        if (skipReason != null) {
            state.value.currentTaskSummary(task.id.value)?.let { currentTask ->
                store.accept(SharedTasksIntent.TaskStatusUpdateSucceeded(currentTask))
            }
            diagnosticsLogger(
                "tasks_status_update_skip reason=${skipReason.logValue} " +
                    "taskId=${task.id.value} taskStatus=${task.status.name} requestedStatus=${status.name}"
            )
            return
        }
        val mutationServerId = useCase.currentServerId()
        val sharedStore = sharedTasksDataStore
        val mutationPermit =
            if (sharedStore != null && mutationServerId != null) {
                sharedStore.beginStatusMutation(
                    serverId = mutationServerId.value,
                    scope = scope,
                    taskId = task.id,
                    expectedRevision = task.revision,
                    status = status
                )
            } else {
                null
            }
        val mutationTask =
            if (sharedStore == null) {
                task
            } else {
                mutationPermit?.previousTask
            }
        if (mutationServerId == null || mutationTask == null) {
            diagnosticsLogger(
                "tasks_status_update_reject reason=missing_local_projection taskId=${task.id.value} " +
                    "revision=${task.revision ?: -1L}"
            )
            events.emit(
                SharedTasksEvent.OperationFailed(
                    code = "tasks_local_projection_missing",
                    operation = SharedTasksOperation.UpdateStatus,
                )
            )
            return
        }
        store.accept(SharedTasksIntent.UpdateTaskStatus(task.id.value, status))
        events.emit(SharedTasksEvent.StatusApplied(task.id.value, status))
        try {
            when (
                val result =
                    useCase.updateTaskStatus(
                        mutationServerId,
                        TasksStatusUpdateRequest(mutationTask.id, status, reason)
                    )
            ) {
                is DataResult.Content -> {
                    val acceptedTask =
                        if (sharedStore == null) {
                            result.data.task
                        } else {
                            mutationPermit?.let { permit ->
                                sharedStore.completeStatusMutation(permit, result.data.task)
                            }
                        }
                    if (acceptedTask != null) {
                        store.accept(SharedTasksIntent.TaskStatusUpdateSucceeded(acceptedTask))
                    } else {
                        diagnosticsLogger(
                            "tasks_status_result_ignore reason=permit_superseded taskId=${task.id.value} " +
                                "serverId=${mutationServerId.value}"
                        )
                    }
                }
                else -> {
                    val errorCode = result.failureCodeOrNull() ?: "tasks_status_unknown"
                    if (
                        errorCode == status.taskStatusAlreadyAppliedErrorCode() ||
                        errorCode == TASKS_STATUS_APPLIED_WITHOUT_PROJECTION
                    ) {
                        val acceptedTask =
                            if (sharedStore == null) {
                                state.value.currentTaskSummary(task.id.value)?.copy(status = status)
                                    ?: mutationTask.copy(status = status)
                            } else {
                                mutationPermit?.let { permit ->
                                    sharedStore.completeStatusMutationWithoutProjection(permit)
                                }
                            }
                        if (acceptedTask != null) {
                            store.accept(SharedTasksIntent.TaskStatusUpdateSucceeded(acceptedTask))
                            if (sharedStore != null) {
                                runtimeScope.launch { load(SharedTasksRouteIntent.Refresh) }
                            }
                            diagnosticsLogger(
                                "tasks_status_update_accepted taskId=${task.id.value} status=${status.name} " +
                                    "serverCode=$errorCode"
                            )
                        } else {
                            diagnosticsLogger(
                                "tasks_status_result_ignore reason=permit_superseded taskId=${task.id.value} " +
                                    "serverId=${mutationServerId.value} serverCode=$errorCode"
                            )
                        }
                    } else {
                        val restoredTask =
                            if (sharedStore == null) {
                                mutationTask
                            } else {
                                mutationPermit?.let { permit -> sharedStore.rollbackStatusMutation(permit) }
                            }
                        if (restoredTask != null) {
                            events.emit(
                                SharedTasksEvent.OperationFailed(
                                    code = errorCode,
                                    traceId = result.failureTraceIdOrNull(),
                                    serverMessage = result.failureServerMessageOrNull(),
                                    serverCode = result.failureServerCodeOrNull(),
                                    operation = SharedTasksOperation.UpdateStatus,
                                )
                            )
                            store.accept(
                                SharedTasksIntent.TaskStatusUpdateFailed(
                                    previousTask = restoredTask,
                                    errorCode = errorCode
                                )
                            )
                        } else {
                            diagnosticsLogger(
                                "tasks_status_failure_ignore reason=permit_superseded taskId=${task.id.value} " +
                                    "serverId=${mutationServerId.value} errorCode=$errorCode"
                            )
                        }
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            withContext(NonCancellable) {
                val restoredTask =
                    if (sharedStore == null) {
                        mutationTask
                    } else {
                        mutationPermit?.let { permit -> sharedStore.rollbackStatusMutation(permit) }
                    }
                store.accept(
                    SharedTasksIntent.TaskStatusUpdateCancelled(
                        taskId = mutationTask.id.value,
                        restoredTask = restoredTask,
                    )
                )
            }
            throw cancellation
        } catch (_: Throwable) {
            val restoredTask =
                if (sharedStore == null) {
                    mutationTask
                } else {
                    mutationPermit?.let { permit -> sharedStore.rollbackStatusMutation(permit) }
                }
            if (restoredTask != null) {
                events.emit(SharedTasksEvent.OperationFailed("tasks_status_network", operation = SharedTasksOperation.UpdateStatus))
                store.accept(SharedTasksIntent.TaskStatusUpdateFailed(restoredTask, "tasks_status_network"))
            } else {
                diagnosticsLogger(
                    "tasks_status_failure_ignore reason=permit_superseded taskId=${task.id.value} " +
                        "serverId=${mutationServerId.value} errorCode=tasks_status_network"
                )
            }
        }
    }

    private suspend fun assignTask(
        task: TaskSummary,
        assignee: MemberProfile?,
        reason: String? = null,
        answers: List<String> = emptyList(),
    ) {
        val serverId = useCase.currentServerId()
        val sharedStore = sharedTasksDataStore
        val mutationPermit =
            if (sharedStore != null && serverId != null) {
                sharedStore.beginAssignMutation(
                    serverId = serverId.value,
                    scope = scope,
                    taskId = task.id,
                    expectedRevision = task.revision,
                    assignee = assignee
                )
            } else {
                null
            }
        val mutationTask =
            if (sharedStore == null) {
                task
            } else {
                mutationPermit?.previousTask
            }
        if (serverId == null || mutationTask == null) {
            diagnosticsLogger(
                "tasks_assign_reject reason=missing_local_projection taskId=${task.id.value} " +
                    "revision=${task.revision ?: -1L}"
            )
            events.emit(
                SharedTasksEvent.OperationFailed(
                    code = "tasks_local_projection_missing",
                    operation = SharedTasksOperation.AssignTask,
                )
            )
            return
        }
        store.accept(SharedTasksIntent.TaskAssignStarted(mutationTask.id.value, assignee))
        try {
            when (
                val result =
                    useCase.assignTask(
                        serverId,
                        mutationTask.id,
                        assignee,
                        expectedRevision = mutationTask.revision,
                        reason = reason,
                        answers = answers,
                    )
            ) {
                is DataResult.Content -> {
                    val acceptedTask =
                        if (sharedStore == null) {
                            result.data.task
                        } else {
                            mutationPermit?.let { permit ->
                                sharedStore.completeStatusMutation(permit, result.data.task)
                            }
                        }
                    if (acceptedTask != null) {
                        store.accept(SharedTasksIntent.TaskAssignSucceeded(acceptedTask))
                    } else {
                        diagnosticsLogger(
                            "tasks_assign_result_ignore reason=permit_superseded taskId=${task.id.value} " +
                                "serverId=${serverId.value}"
                        )
                    }
                }
                else -> {
                    val errorCode = result.failureCodeOrNull() ?: "tasks_assign_unknown"
                    val restoredTask =
                        if (sharedStore == null) {
                            mutationTask
                        } else {
                            mutationPermit?.let { permit -> sharedStore.rollbackStatusMutation(permit) }
                        }
                    if (restoredTask != null) {
                        events.emit(
                            SharedTasksEvent.OperationFailed(
                                code = errorCode,
                                traceId = result.failureTraceIdOrNull(),
                                serverMessage = result.failureServerMessageOrNull(),
                                serverCode = result.failureServerCodeOrNull(),
                                operation = SharedTasksOperation.AssignTask,
                            )
                        )
                        store.accept(SharedTasksIntent.TaskAssignFailed(restoredTask, errorCode))
                    } else {
                        diagnosticsLogger(
                            "tasks_assign_failure_ignore reason=permit_superseded taskId=${task.id.value} " +
                                "serverId=${serverId.value} errorCode=$errorCode"
                        )
                    }
                    // Server contract: a lost OCC race means our projected revision is
                    // stale; re-read once so the next attempt carries a fresh token.
                    if (errorCode == TASKS_ASSIGN_CONFLICT) {
                        runtimeScope.launch { load(SharedTasksRouteIntent.Refresh) }
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            withContext(NonCancellable) {
                val restoredTask =
                    if (sharedStore == null) {
                        mutationTask
                    } else {
                        mutationPermit?.let { permit -> sharedStore.rollbackStatusMutation(permit) }
                    }
                store.accept(
                    SharedTasksIntent.TaskAssignCancelled(
                        taskId = mutationTask.id.value,
                        restoredTask = restoredTask,
                    )
                )
            }
            throw cancellation
        } catch (_: Throwable) {
            val restoredTask =
                if (sharedStore == null) {
                    mutationTask
                } else {
                    mutationPermit?.let { permit -> sharedStore.rollbackStatusMutation(permit) }
                }
            if (restoredTask != null) {
                events.emit(SharedTasksEvent.OperationFailed("tasks_assign_network", operation = SharedTasksOperation.AssignTask))
                store.accept(SharedTasksIntent.TaskAssignFailed(restoredTask, "tasks_assign_network"))
            } else {
                diagnosticsLogger(
                    "tasks_assign_failure_ignore reason=permit_superseded taskId=${task.id.value} " +
                        "serverId=${serverId.value} errorCode=tasks_assign_network"
                )
            }
        }
    }

    /**
     * Edits [task]'s title or description (web taskStore `amendTask`, slock #14114): not optimistic,
     * the head keeps the draft until the server answers. [expectedRevision] is the OCC token (the
     * revision the editor saves against). A saved edit folds into this list and the shared task
     * projection, so every page showing the task follows at once; other readers get the server's
     * `task:updated`. The write runs in this store's scope, so it lands even when the editor that
     * asked for it is gone.
     */
    suspend fun amendTask(task: TaskSummary, patch: TaskAmendPatch, expectedRevision: Long?): TaskAmendResult {
        if (state.value.standIn) {
            diagnosticsLogger("tasks_amend_update_skip reason=offline_stand_in taskId=${task.id.value}")
            return TaskAmendResult.Failed(ScreenError(code = "tasks_local_projection_missing", retryable = true, traceId = null))
        }
        return runtimeScope.async {
            val serverId =
                useCase.currentServerId()
                    ?: return@async TaskAmendResult.Failed(ScreenError(code = "selected_server_missing", retryable = false, traceId = null))
            val result =
                try {
                    useCase.amendTask(serverId, task.id, patch, expectedRevision)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    TaskAmendResult.Failed(ScreenError(code = "tasks_amend_network", retryable = true))
                }
            diagnosticsLogger(
                "tasks_amend taskId=${task.id.value} field=${patch.amendedFieldsLabel()} " +
                    "expectedRevision=${expectedRevision ?: -1L} result=${result::class.simpleName}"
            )
            if (result is TaskAmendResult.Saved) applySavedTask(serverId, result.task)
            result
        }.await()
    }

    /**
     * Adds or removes tasks of its board that [task] starts after (`POST /tasks/:taskId/after`,
     * web `updateTaskAfter`, botiverse/slock `#19969`). Not optimistic: waits for the server and
     * folds the returned task into this list and the shared projection. On a 409 conflict (stale
     * revision, cycle, closed prerequisite, max dependencies), re-reads the task from the server
     * before returning so the head reflects what the server currently holds.
     */
    suspend fun updateTaskAfter(
        task: TaskSummary,
        add: List<Int> = emptyList(),
        remove: List<Int> = emptyList(),
    ): TaskAfterUpdateResult {
        if (state.value.standIn) {
            diagnosticsLogger("tasks_after_update_skip reason=offline_stand_in taskId=${task.id.value}")
            return TaskAfterUpdateResult.Failed(ScreenError(code = "tasks_local_projection_missing", retryable = true, traceId = null))
        }
        return runtimeScope.async {
            val serverId =
                useCase.currentServerId()
                    ?: return@async TaskAfterUpdateResult.Failed(ScreenError(code = "selected_server_missing", retryable = false, traceId = null))
            val result =
                try {
                    useCase.updateTaskAfter(
                        serverId = serverId,
                        taskId = task.id,
                        add = add,
                        remove = remove,
                        expectedRevision = task.revision,
                    )
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    TaskAfterUpdateResult.Failed(ScreenError(code = "tasks_after_network", retryable = true))
                }
            diagnosticsLogger(
                "tasks_after taskId=${task.id.value} add=${add.size} remove=${remove.size} " +
                    "expectedRevision=${task.revision ?: -1L} result=${result::class.simpleName}"
            )
            when (result) {
                is TaskAfterUpdateResult.Saved -> applySavedTask(serverId, result.task)
                is TaskAfterUpdateResult.Conflict -> {
                    val channelId = task.channelId
                    val taskNumber = task.taskNumber
                    if (channelId != null && taskNumber != null) {
                        val refreshed =
                            try {
                                useCase.loadChannelTaskByNumber(serverId, channelId, taskNumber)
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (_: Throwable) {
                                null
                            }
                        if (refreshed is DataResult.Content && refreshed.data.task.id == task.id) {
                            applySavedTask(serverId, refreshed.data.task)
                        }
                    }
                }
                is TaskAfterUpdateResult.Failed -> Unit
            }
            result
        }.await()
    }

    /**
     * Deletes [task] (web `useTaskDeleteMenu`, slock #14115): not optimistic, the confirmation waits
     * for the server. Null once deleted (the task leaves this list and the shared projection), else
     * the refusal with the server's sentence and trace ID. Runs in this store's scope.
     */
    suspend fun deleteTask(task: TaskSummary): ScreenError? {
        if (state.value.standIn) {
            diagnosticsLogger("tasks_delete_update_skip reason=offline_stand_in taskId=${task.id.value}")
            return ScreenError(code = "tasks_local_projection_missing", retryable = true, traceId = null)
        }
        return runtimeScope.async {
            val serverId =
                useCase.currentServerId()
                    ?: return@async ScreenError(code = "selected_server_missing", retryable = false, traceId = null)
            val result =
                try {
                    useCase.deleteTask(serverId, task.id)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    DataResult.Error(ScreenError(code = "tasks_delete_network", retryable = true))
                }
            diagnosticsLogger("tasks_delete taskId=${task.id.value} result=${result::class.simpleName}")
            when (result) {
                is DataResult.Content,
                is DataResult.Empty -> {
                    sharedTasksDataStore?.removeTaskForCurrentOwner(serverId.value, task.id)
                    store.accept(SharedTasksIntent.TaskRemoved(task.id.value))
                    null
                }
                is DataResult.Error -> result.error
                is DataResult.NoPermission ->
                    ScreenError(
                        code = result.blocker.code,
                        retryable = false,
                        serverMessage = result.blocker.serverMessage,
                        serverCode = result.blocker.serverCode,
                        traceId = result.blocker.traceId,
                    )
            }
        }.await()
    }

    /**
     * Hands [task] back from the hand-off card (web `TaskHandoffCardActions.tsx` `assignBack`,
     * `slock#19242`): non-optimistic, carries [expectedRevision] so a concurrently reassigned task
     * is refused (409) instead of taken from its new holder. Returns `null` on success (folding the
     * updated task into the store and shared projection), else the [ScreenError] for the toast.
     */
    suspend fun handBackTask(
        task: TaskSummary,
        assignee: MemberProfile,
        expectedRevision: Long?,
        reason: String? = null,
        answerIndex: Int? = null,
    ): ScreenError? {
        if (state.value.standIn) {
            diagnosticsLogger("tasks_handback_skip reason=offline_stand_in taskId=${task.id.value}")
            return ScreenError(code = "tasks_local_projection_missing", retryable = true, traceId = null)
        }
        return runtimeScope.async {
            val serverId =
                useCase.currentServerId()
                    ?: return@async ScreenError(code = "selected_server_missing", retryable = false, traceId = null)
            val result =
                try {
                    useCase.assignTask(
                        serverId = serverId,
                        taskId = task.id,
                        assignee = assignee,
                        expectedRevision = expectedRevision,
                        reason = reason,
                        answerIndex = answerIndex,
                    )
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    DataResult.Error(ScreenError(code = "tasks_assign_network", retryable = true))
                }
            diagnosticsLogger(
                "tasks_handback taskId=${task.id.value} expectedRevision=${expectedRevision ?: -1L} " +
                    "result=${result::class.simpleName}"
            )
            when (result) {
                is DataResult.Content -> {
                    applySavedTask(serverId, result.data.task)
                    null
                }
                is DataResult.Empty -> null
                is DataResult.Error -> {
                    if (result.error.code == TASKS_ASSIGN_CONFLICT) {
                        load(SharedTasksRouteIntent.Refresh)
                    }
                    result.error
                }
                is DataResult.NoPermission ->
                    ScreenError(
                        code = result.blocker.code,
                        retryable = false,
                        serverMessage = result.blocker.serverMessage,
                        serverCode = result.blocker.serverCode,
                        traceId = result.blocker.traceId,
                    )
            }
        }.await()
    }

    /**
     * Runs a Tasks v2 bulk action on [tasks] (web `TasksPage.tsx` `runBatch` + `tasksBatch.ts`,
     * slock #13852). Single-flight: returns null while another batch is already running. Tasks the
     * viewer may not change are skipped; failed/refused tasks stay selected after the batch ends,
     * while a clean run clears the selection. Runs in this store's scope so writes complete even if
     * the toolbar leaves composition.
     */
    suspend fun runBatchAction(
        action: TasksBatchAction,
        tasks: List<TaskSummary>,
        viewer: TasksBatchViewer,
    ): TasksBatchOutcome? {
        if (tasks.isEmpty()) return TasksBatchOutcome(done = 0, skipped = 0, failedIds = emptyList())
        if (state.value.standIn) {
            diagnosticsLogger("tasks_batch_skip reason=offline_stand_in action=${action::class.simpleName} count=${tasks.size}")
            return TasksBatchOutcome(
                done = 0,
                skipped = tasks.size,
                failedIds = tasks.map { it.id.value },
                firstError = ScreenError(code = "tasks_local_projection_missing", retryable = true),
            )
        }
        if (!batchInFlight.compareAndSet(expect = false, update = true)) return null
        store.accept(SharedTasksIntent.BatchActionStarted)
        return runtimeScope.async {
            var failedIdsToKeep = tasks.map { it.id.value }
            try {
                val serverId = useCase.currentServerId()
                if (serverId == null) {
                    val outcome =
                        TasksBatchOutcome(
                            done = 0,
                            skipped = tasks.size,
                            failedIds = tasks.map { it.id.value },
                            firstError = ScreenError(code = "selected_server_missing", retryable = false),
                        )
                    failedIdsToKeep = outcome.failedIds
                    return@async outcome
                }
                val deletedIds = mutableListOf<String>()
                val deletedIdsLock = Mutex()
                val outcome =
                    runTasksBatch(
                        action = action,
                        tasks = tasks,
                        viewer = viewer,
                    ) { currentAction, task ->
                        executeSingleBatchTask(
                            serverId = serverId,
                            action = currentAction,
                            task = task,
                            onDeleted = { deletedId ->
                                deletedIdsLock.withLock { deletedIds += deletedId }
                            },
                        )
                    }
                if (deletedIds.isNotEmpty() && queryStoreDelegate.isInitialized()) {
                    queryStoreDelegate.value.onTasksDeleted(deletedIds.toSet())
                }
                failedIdsToKeep = outcome.failedIds
                diagnosticsLogger(
                    "tasks_batch action=${action::class.simpleName} requested=${tasks.size} " +
                        "done=${outcome.done} skipped=${outcome.skipped} failed=${outcome.failedIds.size}"
                )
                outcome
            } finally {
                store.accept(SharedTasksIntent.BatchActionFinished(failedIdsToKeep))
                batchInFlight.value = false
            }
        }.await()
    }

    private suspend fun executeSingleBatchTask(
        serverId: ServerId,
        action: TasksBatchAction,
        task: TaskSummary,
        onDeleted: suspend (String) -> Unit,
    ): ScreenError? =
        when (action) {
            is TasksBatchAction.Status -> {
                ensureQueryRowInProjection(task)
                when (
                    val result =
                        useCase.updateTaskStatus(
                            serverId,
                            TasksStatusUpdateRequest(task.id, action.status, reason = null),
                        )
                ) {
                    is DataResult.Content -> {
                        applySavedTask(serverId, result.data.task)
                        null
                    }
                    else -> {
                        val errorCode = result.failureCodeOrNull() ?: "tasks_status_unknown"
                        if (
                            errorCode == action.status.taskStatusAlreadyAppliedErrorCode() ||
                            errorCode == TASKS_STATUS_APPLIED_WITHOUT_PROJECTION
                        ) {
                            val updated = (state.value.currentTaskSummary(task.id.value) ?: task).copy(status = action.status)
                            applySavedTask(serverId, updated)
                            null
                        } else {
                            result.toBatchScreenError(fallbackCode = "tasks_status_unknown")
                        }
                    }
                }
            }
            is TasksBatchAction.Assignee -> {
                ensureQueryRowInProjection(task)
                when (
                    val result =
                        useCase.assignTask(
                            serverId = serverId,
                            taskId = task.id,
                            assignee = action.assignee,
                            expectedRevision = task.revision,
                        )
                ) {
                    is DataResult.Content -> {
                        applySavedTask(serverId, result.data.task)
                        null
                    }
                    else -> result.toBatchScreenError(fallbackCode = "tasks_assign_unknown")
                }
            }
            TasksBatchAction.Follow -> {
                val conversationId =
                    task.directTaskConversationChannelIdOrNull()
                        ?: when (val openResult = useCase.openTaskConversation(serverId, task.id)) {
                            is DataResult.Content -> openResult.data.conversationChannelId
                            else -> return openResult.toBatchScreenError(fallbackCode = "tasks_conversation_unknown")
                        }
                when (val followResult = useCase.followTaskConversation(serverId, conversationId)) {
                    is DataResult.Content,
                    is DataResult.Empty -> null
                    else -> followResult.toBatchScreenError(fallbackCode = "tasks_follow_unknown")
                }
            }
            TasksBatchAction.Delete -> {
                when (val result = useCase.deleteTask(serverId, task.id)) {
                    is DataResult.Content,
                    is DataResult.Empty -> {
                        sharedTasksDataStore?.removeTaskForCurrentOwner(serverId.value, task.id)
                        store.accept(SharedTasksIntent.TaskRemoved(task.id.value))
                        onDeleted(task.id.value)
                        null
                    }
                    else -> result.toBatchScreenError(fallbackCode = "tasks_delete_unknown")
                }
            }
        }

    private fun DataResult<*>.toBatchScreenError(fallbackCode: String): ScreenError =
        when (this) {
            is DataResult.Error -> error
            is DataResult.NoPermission ->
                ScreenError(
                    code = blocker.code,
                    retryable = false,
                    serverMessage = blocker.serverMessage,
                    serverCode = blocker.serverCode,
                    traceId = blocker.traceId,
                )
            else -> ScreenError(code = fallbackCode, retryable = false)
        }

    private suspend fun applySavedTask(serverId: ServerId, task: TaskSummary) {
        val sharedStore = sharedTasksDataStore
        if (sharedStore == null) {
            store.accept(SharedTasksIntent.TaskStatusUpdateSucceeded(task))
            return
        }
        when (sharedStore.upsertTaskForCurrentServer(serverId.value, task)) {
            SharedTaskFactFoldOutcome.Accepted -> store.accept(SharedTasksIntent.TaskStatusUpdateSucceeded(task))
            else -> diagnosticsLogger("tasks_amend_fold_ignore taskId=${task.id.value} serverId=${serverId.value}")
        }
    }

    private suspend fun createTasks(operation: TasksCreateOperationId, titles: List<String>, status: TaskStatus? = null) {
        val serverId = useCase.currentServerId()
        val isLocalChannelScope = scope is SharedTasksScope.Channel && scope.channelId == operation.channelId
        if (serverId == null || !isLocalChannelScope) {
            val errorCode = "tasks_local_projection_missing"
            diagnosticsLogger(
                "tasks_create_reject reason=missing_local_projection channelId=${operation.channelId.value}"
            )
            if (store.accept(SharedTasksIntent.CreateTasksFailed(operation, errorCode))) {
                events.emit(SharedTasksEvent.OperationFailed(errorCode, operation = SharedTasksOperation.CreateTasks))
            }
            return
        }
        try {
            when (
                val result =
                    useCase.createTasks(
                        serverId,
                        TasksCreateRequest(operation.channelId, titles, status)
                    )
            ) {
                is DataResult.Content -> {
                    if (store.accept(SharedTasksIntent.CreateTasksSucceeded(operation, result.data))) {
                        result.data.tasks.forEach { task ->
                            publishSharedTaskUpdate(task, "create_result", serverId)
                        }
                        // Re-fetch the active scope so the board/list reflects server-side
                        // canonical ordering and any derived counts after create.
                        load(SharedTasksRouteIntent.Refresh)
                    }
                }
                else -> {
                    val errorCode = result.failureCodeOrNull() ?: "tasks_create_unknown"
                    if (store.accept(SharedTasksIntent.CreateTasksFailed(operation, errorCode))) {
                        events.emit(
                            SharedTasksEvent.OperationFailed(
                                code = errorCode,
                                traceId = result.failureTraceIdOrNull(),
                                serverMessage = result.failureServerMessageOrNull(),
                                serverCode = result.failureServerCodeOrNull(),
                                operation = SharedTasksOperation.CreateTasks,
                            )
                        )
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            val errorCode = "tasks_create_network"
            if (store.accept(SharedTasksIntent.CreateTasksFailed(operation, errorCode))) {
                events.emit(SharedTasksEvent.OperationFailed(errorCode, operation = SharedTasksOperation.CreateTasks))
            }
        }
    }

    fun clear() {
        loadJob?.cancel()
        observeJob?.cancel()
        queryProjectionObserveJob?.cancel()
        queryProjectionObserveJob = null
        queryProjectionObservedServerId = null
        freshnessObserveJob?.cancel()
        freshnessObserveJob = null
        freshnessObservers.clear()
        freshnessCatchUpInFlight = false
        freshnessGate.reset()
        cancelAllTaskMutationJobs()
        createJob?.cancel()
        loadMoreJob?.cancel()
        statusSeedJob?.cancel()
        statusLoadJobs.values.forEach { it.cancel() }
        statusLoadJobs.clear()
    }

    override fun onCleared() {
        clear()
        super.onCleared()
    }
}

@RaftCoreInternalApi enum class TasksRefreshSkipReason {
    InFlight,
    FreshSnapshot
}

@RaftCoreInternalApi fun DataRequestPriority.canUpgradeTasksLoad(activePriority: DataRequestPriority?): Boolean =
    activePriority == DataRequestPriority.Background && this != DataRequestPriority.Background

private fun SharedTasksScope.tasksScopeDiagnostics(): String =
    when (this) {
        SharedTasksScope.Server -> "server"
        is SharedTasksScope.Channel -> "channel:${channelId.value}"
    }

@RaftCoreInternalApi fun tasksRefreshSkipReason(
    inFlight: Boolean,
    hasSnapshot: Boolean,
    snapshotAgeMs: Long?,
    staleWindowMs: Long,
    forceRefresh: Boolean
): TasksRefreshSkipReason? {
    if (inFlight) return TasksRefreshSkipReason.InFlight
    if (!forceRefresh && hasSnapshot && snapshotAgeMs != null && snapshotAgeMs in 0 until staleWindowMs) {
        return TasksRefreshSkipReason.FreshSnapshot
    }
    return null
}

@RaftCoreInternalApi fun TasksUiState.hasCompletedTasksSnapshot(): Boolean =
    loadState is ScreenLoadState.Content || loadState is ScreenLoadState.Empty

@RaftCoreInternalApi fun DataResult<TaskSnapshot>.isCompletedTasksSnapshot(): Boolean =
    this is DataResult.Content || this is DataResult.Empty

private fun SharedTasksRouteIntent.tasksRefreshReason(): String =
    when (this) {
        SharedTasksRouteIntent.Start -> "start"
        SharedTasksRouteIntent.StartBackground -> "background_start"
        SharedTasksRouteIntent.Refresh -> "manual"
        SharedTasksRouteIntent.CatchUp -> "catch_up"
        SharedTasksRouteIntent.SilentPull -> "silent_pull"
        is SharedTasksRouteIntent.ObserveFreshness -> "observe_freshness"
        is SharedTasksRouteIntent.StopObservingFreshness -> "stop_observing_freshness"
        is SharedTasksRouteIntent.SelectFilter -> "filter"
        is SharedTasksRouteIntent.UpdateStatus -> "status"
        is SharedTasksRouteIntent.AssignTask -> "assign"
        is SharedTasksRouteIntent.ApplyTaskStatus -> "apply_task_status"
        is SharedTasksRouteIntent.ApplyTaskUpdate -> "apply_task_update"
        SharedTasksRouteIntent.LoadMore -> "load_more"
        is SharedTasksRouteIntent.LoadMoreStatus -> "load_more_status_${status.name}"
        SharedTasksRouteIntent.EnterBoard -> "enter_board"
        SharedTasksRouteIntent.ClearNavigationError -> "navigation"
        is SharedTasksRouteIntent.SeedContent -> "seed"
        is SharedTasksRouteIntent.CreateTasks -> "create"
        is SharedTasksRouteIntent.ToggleTaskSelection -> "toggle_selection"
        is SharedTasksRouteIntent.SelectTasks -> "select_tasks"
        SharedTasksRouteIntent.ClearTaskSelection -> "clear_selection"
        is SharedTasksRouteIntent.PruneTaskSelection -> "prune_selection"
    }

private fun DataResult<TaskSnapshot>.tasksDiagnosticsSummary(): String =
    when (this) {
        is DataResult.Content ->
            "result=content tasks=${data.tasks.size} counts=${data.summaryCounts.values.sum()}"
        is DataResult.Empty ->
            "result=empty code=${reason.name} tasks=0"
        is DataResult.Error ->
            "result=error code=${error.code} tasks=0"
        is DataResult.NoPermission ->
            "result=no_permission code=${blocker.code} tasks=0"
    }

class SharedTasksStore(
    initialState: TasksUiState = TasksUiState(ScreenLoadState.Loading),
    scope: CoroutineScope,
    transitionLogger: (MviTransition<SharedTasksIntent>) -> Unit = {}
) {
    private val runtime =
        MviStoreRuntime(
            initialState = initialState,
            scope = scope,
            reduce = { state, intent -> state.reduce(intent) },
            transitionLogger = transitionLogger
        )
    val state: StateFlow<TasksUiState> = runtime.state

    fun dispatch(intent: SharedTasksIntent) {
        runtime.dispatch(intent)
    }

    fun accept(intent: SharedTasksIntent): Boolean = runtime.accept(intent)
}

fun TasksUiState.reduce(intent: SharedTasksIntent): TasksUiState =
    when (intent) {
        SharedTasksIntent.StartLoadingCurrentFilter -> withLoading(selectedFilter)
        is SharedTasksIntent.SetResult ->
            intent.result
                .toTasksUiState(intent.selectedFilter)
                .withCreateOperationFrom(this)

                // Pagination position is owned by the walk (LoadMore), not by a
                // snapshot/projection emission: preserve it so a shared
                // projectionFlow emission does not silently reset the cursor.
                // Likewise `refreshing` belongs to the network refresh: every load re-subscribes
                // the projection, which replays the cached snapshot at once, and that replay must
                // not end the refresh it started (header spinner, pull-to-refresh indicator).
                // MergeRefreshResult / RefreshFailed end it.
                .copy(nextCursor = nextCursor, hasMore = hasMore, loadingMore = loadingMore, refreshing = refreshing && !intent.endsRefresh)
        is SharedTasksIntent.MergeRefreshResult -> mergeTasksRefreshResult(intent.result, intent.selectedFilter)
        is SharedTasksIntent.SetContent ->
            copy(
                loadState = ScreenLoadState.Content(intent.snapshot.toTasksContent()),
                selectedFilter = intent.selectedFilter,
                refreshing = false
            )
        is SharedTasksIntent.SeedContent ->
            if (hasCompletedTasksSnapshot()) {
                this
            } else {
                copy(
                    loadState = ScreenLoadState.Content(intent.snapshot.toTasksContent()),
                    selectedFilter = intent.selectedFilter,
                    refreshing = false
                )
            }
        is SharedTasksIntent.SeedStoredStandIn ->
            if (hasCompletedTasksSnapshot()) {
                this
            } else {
                copy(
                    loadState = ScreenLoadState.Content(intent.snapshot.toTasksContent()),
                    refreshing = true,
                    standIn = true
                )
            }
        is SharedTasksIntent.StartLoading -> withLoading(intent.filter ?: selectedFilter)
        is SharedTasksIntent.RefreshFailed -> withRefreshFailure(intent.errorCode)
        is SharedTasksIntent.UpdateTaskStatus -> withTaskStatusUpdating(intent.taskId, intent.nextStatus)
        is SharedTasksIntent.TaskStatusUpdateSucceeded -> withTaskStatusUpdateSuccess(intent.task)
        is SharedTasksIntent.TaskRemoved -> {
            val nextSelection = selectedTaskIds - intent.taskId
            val nextStatusUpdating = statusUpdatingTaskIds - intent.taskId
            val nextAssignUpdating = assignUpdatingTaskIds - intent.taskId
            val contentState = loadState as? ScreenLoadState.Content
            if (contentState == null) {
                copy(
                    selectedTaskIds = nextSelection,
                    statusUpdatingTaskIds = nextStatusUpdating,
                    assignUpdatingTaskIds = nextAssignUpdating,
                )
            } else {
                val removed = contentState.data.tasks.firstOrNull { it.id.value == intent.taskId }
                val rest =
                    contentState.data.tasks
                        .filterNot { it.id.value == intent.taskId }
                        .map { row -> if (removed != null) row.withoutRemovedTaskDependency(removed) else row }
                copy(
                    loadState = ScreenLoadState.Content(contentState.data.copy(tasks = rest, summaryCounts = rest.summaryCounts())),
                    selectedTaskIds = nextSelection,
                    statusUpdatingTaskIds = nextStatusUpdating,
                    assignUpdatingTaskIds = nextAssignUpdating,
                )
            }
        }
        is SharedTasksIntent.TaskStatusUpdateFailed ->
            withTaskStatusUpdateFailure(
                previousTask = intent.previousTask,
                errorCode = intent.errorCode
            )
        is SharedTasksIntent.TaskStatusUpdateCancelled ->
            withTaskMutationCancelled(
                taskId = intent.taskId,
                restoredTask = intent.restoredTask,
                isAssign = false,
            )
        is SharedTasksIntent.TaskAssignStarted ->
            withTaskAssignUpdating(taskId = intent.taskId, assignee = intent.assignee)
        is SharedTasksIntent.TaskAssignSucceeded -> withTaskAssignUpdateSuccess(intent.task)
        is SharedTasksIntent.TaskAssignFailed ->
            withTaskAssignUpdateFailure(
                previousTask = intent.previousTask,
                errorCode = intent.errorCode
            )
        is SharedTasksIntent.TaskAssignCancelled ->
            withTaskMutationCancelled(
                taskId = intent.taskId,
                restoredTask = intent.restoredTask,
                isAssign = true,
            )
        is SharedTasksIntent.NavigationFailed -> copy(navigationErrorCode = intent.errorCode)
        is SharedTasksIntent.CreateTasksStarted ->
            if (intent.operation.attempt <= createAttempt) {
                this
            } else {
                copy(
                    navigationErrorCode = null,
                    refreshing = true,
                    createPendingChannelId = intent.operation.channelId.value,
                    createErrorCode = null,
                    createAttempt = intent.operation.attempt,
                    createTerminalAttempt = null
                )
            }
        is SharedTasksIntent.CreateTasksSucceeded ->
            if (!ownsCreateOperation(intent.operation)) {
                this
            } else {
                copy(
                    refreshing = false,
                    navigationErrorCode = null,
                    createPendingChannelId = null,
                    createErrorCode = null,
                    createTerminalAttempt = intent.operation.attempt
                )
            }
        is SharedTasksIntent.CreateTasksFailed ->
            if (!ownsCreateOperation(intent.operation)) {
                this
            } else {
                copy(
                    refreshing = false,
                    navigationErrorCode = intent.errorCode,
                    createPendingChannelId = null,
                    createErrorCode = intent.errorCode,
                    createTerminalAttempt = intent.operation.attempt
                )
            }
        SharedTasksIntent.LoadMore ->
            if (!hasMore || loadingMore || nextCursor == null) {
                this
            } else {
                copy(loadingMore = true, loadMoreErrorCode = null)
            }
        is SharedTasksIntent.LoadMoreSucceeded ->
            withAppendedTasks(intent.tasks, intent.nextCursor)
                .copy(loadingMore = false, loadMoreErrorCode = null)
        is SharedTasksIntent.LoadMoreFailed ->
            // Fail-open: keep whatever is already loaded; only record the error
            // (and, for a stale cursor, drop it so the host refreshes the head).
            copy(
                loadingMore = false,
                loadMoreErrorCode = intent.errorCode,
                nextCursor = if (intent.invalidCursor) null else nextCursor,
                hasMore = if (intent.invalidCursor) false else hasMore
            )
        // ---- Per-status pagination (task #363) --------------------------------
        // Only this status' entry changes; the global triple and every OTHER
        // status' cursor are untouched, so columns cannot corrupt each other.
        is SharedTasksIntent.SeedStatusPage ->
            // Rows and cursor are ONE update: the column's first page becomes
            // visible and its cursor is where the NEXT page continues from.
            withAppendedStatusPage(intent.status, intent.tasks, intent.nextCursor)
        is SharedTasksIntent.LoadMoreStatus -> {
            val page = statusPages[intent.status] ?: TasksStatusPageState()
            if (!page.hasMore || page.loadingMore || page.nextCursor == null) {
                this
            } else {
                copy(statusPages = statusPages + (intent.status to page.copy(loadingMore = true, loadMoreErrorCode = null)))
            }
        }
        is SharedTasksIntent.LoadMoreStatusSucceeded ->
            withAppendedStatusPage(intent.status, intent.tasks, intent.nextCursor)
                .copy(
                    statusPages = (statusPages + (intent.status to
                        (statusPages[intent.status] ?: TasksStatusPageState()).copy(
                            loadingMore = false,
                            loadMoreErrorCode = null
                        )))
                )
        is SharedTasksIntent.LoadMoreStatusFailed -> {
            val page = statusPages[intent.status] ?: TasksStatusPageState()
            copy(
                statusPages = statusPages + (intent.status to page.copy(
                    loadingMore = false,
                    loadMoreErrorCode = intent.errorCode,
                    // A stale cursor drops ONLY this column's cursor.
                    nextCursor = if (intent.invalidCursor) null else page.nextCursor,
                    hasMore = if (intent.invalidCursor) false else page.hasMore
                ))
            )
        }
        is SharedTasksIntent.ToggleTaskSelection -> {
            val next =
                if (intent.taskId in selectedTaskIds) {
                    selectedTaskIds - intent.taskId
                } else {
                    selectedTaskIds + intent.taskId
                }
            copy(selectedTaskIds = next)
        }
        is SharedTasksIntent.SelectTasks ->
            if (intent.taskIds == selectedTaskIds) this else copy(selectedTaskIds = intent.taskIds)
        SharedTasksIntent.ClearTaskSelection ->
            if (selectedTaskIds.isEmpty()) this else copy(selectedTaskIds = emptySet())
        is SharedTasksIntent.PruneTaskSelection -> {
            val pruned = selectedTaskIds.filterTo(LinkedHashSet()) { it in intent.availableTaskIds }
            if (pruned == selectedTaskIds) this else copy(selectedTaskIds = pruned)
        }
        SharedTasksIntent.BatchActionStarted ->
            if (batchActionInFlight) this else copy(batchActionInFlight = true)
        is SharedTasksIntent.BatchActionFinished ->
            copy(
                batchActionInFlight = false,
                selectedTaskIds = intent.failedTaskIds.toSet(),
            )
    }

/** Append one status column's page (task #363): the SAME merge-by-id semantics as
 *  [withAppendedTasks] (never drops loaded rows, no duplicate ids), but only this
 *  status' cursor is advanced — every other column is left alone. */
@RaftCoreInternalApi fun TasksUiState.withAppendedStatusPage(
    status: TaskStatus,
    incoming: List<TaskSummary>,
    nextCursor: String?
): TasksUiState {
    val page = statusPages[status] ?: TasksStatusPageState()
    val merged = if (incoming.isEmpty()) {
        this
    } else {
        val content = (loadState as? ScreenLoadState.Content)
        if (content == null) {
            this
        } else {
            val tasks = mergeTasksById(current = content.data.tasks, incoming = incoming)
            copy(
                loadState = ScreenLoadState.Content(
                    content.data.copy(tasks = tasks, summaryCounts = tasks.summaryCounts())
                )
            )
        }
    }
    return merged.copy(
        statusPages = merged.statusPages + (status to page.copy(
            nextCursor = nextCursor,
            hasMore = nextCursor != null
        ))
    )
}

/** Append a page of tasks, merging by id: existing rows are replaced in place
 *  (so an updated row does not duplicate), new rows are appended, and the
 *  currently loaded items are never dropped (no reset). Summary counts are
 *  recomputed over the merged set. Cursor/`hasMore` come from the server. */
@RaftCoreInternalApi fun TasksUiState.withAppendedTasks(
    incoming: List<TaskSummary>,
    nextCursor: String?
): TasksUiState {
    if (incoming.isEmpty()) {
        return copy(nextCursor = nextCursor, hasMore = nextCursor != null)
    }
    val content = (loadState as? ScreenLoadState.Content) ?: return this
    val merged = mergeTasksById(current = content.data.tasks, incoming = incoming)
    return copy(
        loadState = ScreenLoadState.Content(
            content.data.copy(tasks = merged, summaryCounts = merged.summaryCounts())
        ),
        nextCursor = nextCursor,
        hasMore = nextCursor != null
    )
}

/** Merge [incoming] into [current] keeping first-seen order; an id present in
 *  both is replaced by the incoming row (same position, no duplicate). */
@RaftCoreInternalApi fun mergeTasksById(
    current: List<TaskSummary>,
    incoming: List<TaskSummary>
): List<TaskSummary> {
    if (incoming.isEmpty()) return current
    val incomingById = incoming.associateBy { it.id.value }
    val merged = ArrayList<TaskSummary>(current.size + incoming.size)
    val seen = HashSet<String>(current.size + incoming.size)
    for (task in current) {
        val replacement = incomingById[task.id.value]
        merged.add(replacement ?: task)
        seen.add(task.id.value)
    }
    for (task in incoming) {
        if (seen.add(task.id.value)) {
            merged.add(task)
        }
    }
    return merged
}

private fun TasksUiState.withCreateOperationFrom(previous: TasksUiState): TasksUiState =
    copy(
        statusUpdatingTaskIds = previous.statusUpdatingTaskIds,
        assignUpdatingTaskIds = previous.assignUpdatingTaskIds,
        createPendingChannelId = previous.createPendingChannelId,
        createErrorCode = previous.createErrorCode,
        createAttempt = previous.createAttempt,
        createTerminalAttempt = previous.createTerminalAttempt,
        selectedTaskIds = previous.selectedTaskIds,
        batchActionInFlight = previous.batchActionInFlight,
    )

fun TasksPresentationState.reduce(intent: TasksPresentationIntent): TasksPresentationState =
    when (intent) {
        is TasksPresentationIntent.SetChannelSelectorExpanded -> copy(channelSelectorExpanded = intent.expanded)
        is TasksPresentationIntent.ToggleChannel ->
            copy(
                selectedChannelNames =
                    if (intent.channelName in selectedChannelNames) {
                        selectedChannelNames - intent.channelName
                    } else {
                        selectedChannelNames + intent.channelName
                    }
            )
        TasksPresentationIntent.ClearChannels -> copy(selectedChannelNames = emptySet())
        is TasksPresentationIntent.SelectMode -> copy(selectedMode = intent.mode)
        is TasksPresentationIntent.PruneUnavailableChannels ->
            copy(selectedChannelNames = selectedChannelNames.filter { it in intent.availableChannels }.toSet())
        is TasksPresentationIntent.RenameChannel -> {
            val oldTrimmed = intent.oldName.trim().removePrefix("#").trim()
            val newTrimmed = intent.newName.trim().removePrefix("#").trim()
            if (oldTrimmed.isEmpty() || newTrimmed.isEmpty() || oldTrimmed == newTrimmed || oldTrimmed !in selectedChannelNames) {
                this
            } else {
                copy(selectedChannelNames = (selectedChannelNames - oldTrimmed) + newTrimmed)
            }
        }
        is TasksPresentationIntent.ToggleStatusCollapsed ->
            copy(
                collapsedStatuses =
                    if (intent.status in collapsedStatuses) {
                        collapsedStatuses - intent.status
                    } else {
                        collapsedStatuses + intent.status
                    }
            )
        is TasksPresentationIntent.ToggleCreator ->
            copy(
                selectedCreatorIds =
                    if (intent.memberId in selectedCreatorIds) {
                        selectedCreatorIds - intent.memberId
                    } else {
                        selectedCreatorIds + intent.memberId
                    }
            )
        TasksPresentationIntent.ClearCreators -> copy(selectedCreatorIds = emptySet())
        is TasksPresentationIntent.PruneUnavailableCreators ->
            copy(selectedCreatorIds = selectedCreatorIds.filter { it in intent.availableMemberIds }.toSet())
        is TasksPresentationIntent.ToggleAssignee -> {
            val nextAssignees =
                if (intent.memberId in selectedAssigneeIds) {
                    selectedAssigneeIds - intent.memberId
                } else {
                    selectedAssigneeIds + intent.memberId
                }
            copy(
                selectedAssigneeIds = nextAssignees,
                // Mutual exclusion: choosing an assignee goes to All (web ChannelTasksPanel).
                channelScope = if (nextAssignees.isNotEmpty()) ChannelTasksScope.All else channelScope,
            )
        }
        TasksPresentationIntent.ClearAssignees -> copy(selectedAssigneeIds = emptySet())
        is TasksPresentationIntent.PruneUnavailableAssignees ->
            copy(selectedAssigneeIds = selectedAssigneeIds.filter { it in intent.availableMemberIds }.toSet())
        is TasksPresentationIntent.SelectChannelScope ->
            copy(
                channelScope = intent.scope,
                // Mutual exclusion: switching to For me clears chosen assignees while keeping creators.
                selectedAssigneeIds = if (intent.scope == ChannelTasksScope.ForMe) emptySet() else selectedAssigneeIds,
                // Working hides the Filter control, so close any open channel filter popover/sheet.
                openFilterId =
                    if (intent.scope == ChannelTasksScope.Working && openFilterId == "channel-filter") {
                        null
                    } else {
                        openFilterId
                    },
            )
        is TasksPresentationIntent.SetOpenFilter ->
            copy(
                openFilterId = intent.filterId,
                // Reset the relevant search box when the popover is being closed or swapped
                // so the next open does not reopen with stale text.
                channelSearch = if (intent.filterId == "channel") channelSearch else "",
                creatorSearch = if (intent.filterId == "creator") creatorSearch else "",
                assigneeSearch = if (intent.filterId == "assignee") assigneeSearch else ""
            )
        is TasksPresentationIntent.SetChannelSearch -> copy(channelSearch = intent.text)
        is TasksPresentationIntent.SetCreatorSearch -> copy(creatorSearch = intent.text)
        is TasksPresentationIntent.SetAssigneeSearch -> copy(assigneeSearch = intent.text)
        TasksPresentationIntent.ClearAllFilters ->
            copy(selectedChannelNames = emptySet(), selectedCreatorIds = emptySet(), selectedAssigneeIds = emptySet())
    }

fun TasksContent.visibleContent(
    selectedFilter: TaskStatus?,
    presentationState: TasksPresentationState,
    showChannelFilter: Boolean,
    identityOptions: List<MemberProfile> = emptyList(),
    viewerUserId: String? = null,
): TasksVisibleContent {
    val channelOptions =
        if (showChannelFilter) {
            tasks
                .mapNotNull { it.channelName }
                .distinct()
                .sorted()
        } else {
            emptyList()
        }
    // Web feeds Creator and Assignee from the same server-scoped humans + agents
    // directory. Never rebuild this pool from task projections: an empty list while
    // the directory loads is still authoritative and both chips remain interactive.
    val sharedIdentityOptions =
        identityOptions
            .distinctBy { it.tasksIdentityFilterId() }
            .sortedWith(compareBy({ it.displayName.lowercase() }, { it.tasksIdentityFilterId() }))
    val creatorOptions = sharedIdentityOptions
    val assigneeOptions = sharedIdentityOptions
    val viewerIdentityId = viewerUserId?.trim()?.takeIf { it.isNotBlank() }?.let { "user:$it" }
    val selectedChannels =
        if (showChannelFilter) {
            presentationState.selectedChannelNames.filter { it in channelOptions }.toSet()
        } else {
            emptySet()
        }
    val availableCreatorIds =
        buildSet {
            viewerIdentityId?.let(::add)
            creatorOptions.forEach { add(it.tasksIdentityFilterId()) }
        }
    val selectedCreatorIds =
        presentationState.selectedCreatorIds.filter { it in availableCreatorIds }.toSet()
    val availableAssigneeIds =
        tasksAvailableAssigneeFilterIds(assigneeOptions).let { base ->
            // Channel mode leaves out the viewer under Assignee because "For me" covers them.
            if (!showChannelFilter && viewerIdentityId != null) base - viewerIdentityId else base
        }
    val forMeInChannel = !showChannelFilter && presentationState.channelScope == ChannelTasksScope.ForMe
    val selectedAssigneeIds =
        if (forMeInChannel) {
            emptySet()
        } else {
            presentationState.selectedAssigneeIds.filter { it in availableAssigneeIds }.toSet()
        }
    val channelScopedTasks =
        if (selectedChannels.isEmpty()) {
            tasks
        } else {
            tasks.filter { task -> task.channelName in selectedChannels }
        }
    val channelScopedContent =
        if (channelScopedTasks === tasks) {
            this
        } else {
            copy(
                summaryCounts = channelScopedTasks.summaryCounts(),
                tasks = channelScopedTasks
            )
        }
    val scopeTasks =
        if (forMeInChannel) {
            channelScopedTasks.filter { task -> task.isChannelTaskForViewer(viewerUserId) }
        } else {
            channelScopedTasks
        }
    val creatorScopedTasks =
        if (selectedCreatorIds.isEmpty()) {
            scopeTasks
        } else {
            scopeTasks.filter { task -> task.creator?.tasksIdentityFilterId() in selectedCreatorIds }
        }
    val assigneeScopedTasks =
        if (selectedAssigneeIds.isEmpty()) {
            creatorScopedTasks
        } else {
            creatorScopedTasks.filter { task ->
                val assigneeId = task.assignee?.tasksIdentityFilterId()
                if (assigneeId == null) {
                    TasksUnassignedAssigneeFilterId in selectedAssigneeIds
                } else {
                    assigneeId in selectedAssigneeIds
                }
            }
        }
    val filteredTasks =
        if (selectedFilter == null) {
            assigneeScopedTasks
        } else {
            assigneeScopedTasks.filter { task -> task.status == selectedFilter }
        }
    val filteredContent = channelScopedContent.copy(tasks = filteredTasks)
    return TasksVisibleContent(
        channelOptions = channelOptions,
        selectedChannelNames = selectedChannels,
        creatorOptions = creatorOptions,
        selectedCreatorIds = selectedCreatorIds,
        assigneeOptions = assigneeOptions,
        selectedAssigneeIds = selectedAssigneeIds,
        channelScopedContent = channelScopedContent,
        filteredContent = filteredContent,
        filteredTasks = filteredTasks
    )
}

fun DataResult<TaskSnapshot>.toTasksUiState(selectedFilter: TaskStatus?): TasksUiState =
    TasksUiState(
        loadState =
            when (this) {
                is DataResult.Content -> ScreenLoadState.Content(data.toTasksContent())
                is DataResult.Empty -> ScreenLoadState.Empty(reason)
                is DataResult.Error -> ScreenLoadState.Error(error)
                is DataResult.NoPermission -> ScreenLoadState.NoPermission(blocker)
            },
        selectedFilter = selectedFilter
    )

fun TaskSnapshot.filteredForTasksFilter(filter: TaskStatus?): TaskSnapshot {
    val filteredTasks = filter?.let { status -> tasks.filter { it.status == status } } ?: tasks
    return copy(
        tasks = filteredTasks,
        summaryCounts = tasks.summaryCounts()
    )
}

fun TaskSnapshot.filteredForConversationIds(knownConversationIds: Set<String>): TaskSnapshot {
    val filteredTasks =
        tasks.filter { task ->
            if (knownConversationIds.isNotEmpty()) {
                listOfNotNull(
                    task.channelId?.value,
                    task.threadId?.value
                ).any { it in knownConversationIds }
            } else {
                task.channelId != null || task.threadId != null
            }
        }
    return copy(
        tasks = filteredTasks,
        summaryCounts = filteredTasks.summaryCounts()
    )
}

fun TasksUiState.mergeTasksRefreshResult(
    result: DataResult<TaskSnapshot>,
    selectedFilter: TaskStatus?
): TasksUiState =
    when {
        // A stored stand-in is no fact: an empty list or lost access replaces it (an error keeps it).
        standIn && (result is DataResult.Empty || result is DataResult.NoPermission) ->
            result.toTasksUiState(selectedFilter).copy(refreshing = false).withCreateOperationFrom(this)
        else -> mergeLiveTasksRefreshResult(result, selectedFilter)
    }

private fun TasksUiState.mergeLiveTasksRefreshResult(
    result: DataResult<TaskSnapshot>,
    selectedFilter: TaskStatus?
): TasksUiState =
    when (result) {
        is DataResult.Content ->
            result
                .toTasksUiState(selectedFilter)
                .copy(refreshing = false)
                .withCreateOperationFrom(this)
        is DataResult.Empty ->
            takeIf { loadState is ScreenLoadState.Content }
                ?.copy(
                    selectedFilter = selectedFilter,
                    refreshing = false,
                    navigationErrorCode = result.reason.name
                )
                ?: result.toTasksUiState(selectedFilter).copy(refreshing = false).withCreateOperationFrom(this)
        is DataResult.Error ->
            takeIf { loadState is ScreenLoadState.Content }
                ?.copy(
                    selectedFilter = selectedFilter,
                    refreshing = false,
                    navigationErrorCode = result.error.code
                )
                ?: result.toTasksUiState(selectedFilter).copy(refreshing = false).withCreateOperationFrom(this)
        is DataResult.NoPermission ->
            takeIf { loadState is ScreenLoadState.Content }
                ?.copy(
                    selectedFilter = selectedFilter,
                    refreshing = false,
                    navigationErrorCode = result.blocker.code
                )
                ?: result.toTasksUiState(selectedFilter).copy(refreshing = false).withCreateOperationFrom(this)
    }

fun TasksUiState?.mergeThreadTasksRefreshResult(result: DataResult<TaskSnapshot>): TasksUiState {
    val existing = this
    return when (result) {
        is DataResult.Content -> result.toTasksUiState(null).copy(refreshing = false)
        is DataResult.Empty ->
            existing
                ?.takeIf { it.loadState is ScreenLoadState.Content }
                ?.copy(refreshing = false)
                ?: result.toTasksUiState(null).copy(refreshing = false)
        is DataResult.Error ->
            existing
                ?.takeIf { it.loadState is ScreenLoadState.Content }
                ?.withRefreshFailure(result.error.code)
                ?: result.toTasksUiState(null).copy(refreshing = false)
        is DataResult.NoPermission ->
            existing
                ?.takeIf { it.loadState is ScreenLoadState.Content }
                ?.withRefreshFailure(result.blocker.code)
                ?: result.toTasksUiState(null).copy(refreshing = false)
    }
}

fun List<TaskSummary>.toTasksUiStateForThreadTasks(): TasksUiState =
    TasksUiState(
        loadState =
            if (isEmpty()) {
                ScreenLoadState.Empty(EmptyReason.NoTasks)
            } else {
                ScreenLoadState.Content(
                    TasksContent(
                        summaryCounts = summaryCounts(),
                        tasks = this
                    )
                )
            }
    )

/**
 * The statuses whose Board column gets its own first-page request. Unknown is not a server status,
 * so it never has one. Backlog only once a backlog task has been seen ([backlogSeen]): a server
 * without backlog (before slock #12962) answers 400 to `status=backlog`, and the app has no other
 * signal that the server knows it. Until then the Backlog column shows what the loaded pages hold.
 */
@RaftCoreInternalApi fun tasksBoardSeedStatuses(availableFilters: List<TaskStatus>, backlogSeen: Boolean): List<TaskStatus> =
    availableFilters.ifEmpty { TaskStatus.known }.filter { it.isKnown && (backlogSeen || it != TaskStatus.Backlog) }

/**
 * One column per status, in board order (raft-design tasks.md: Backlog, Todo, In Progress, Done,
 * Closed). In Review is retired for task v2 (#wg-task-v2:f7043517, raft-design decision 0043; web
 * slock #12884 TasksPanel): no empty In Review column, while a pre-v2 task still in it keeps the
 * column so it stays reachable. An [TaskStatus.Unknown] column (a status this build does not know)
 * shows last, only while it holds a task, so such a task never disappears.
 */
fun TasksContent.boardColumns(renderLimit: Int): List<TasksBoardColumn> {
    val tasksByStatus = tasks.groupBy { it.status }
    return TaskStatus.entries.mapNotNull { status ->
        val statusTasks = tasksByStatus[status].orEmpty()
        if (status == TaskStatus.InReview && statusTasks.isEmpty()) return@mapNotNull null
        if (status == TaskStatus.Unknown && statusTasks.isEmpty()) return@mapNotNull null
        TasksBoardColumn(
            status = status,
            totalCount = statusTasks.size,
            tasks = if (renderLimit > 0) statusTasks.take(renderLimit) else statusTasks
        )
    }
}

private val ConversationSectionStatusOrder: Map<TaskStatus, Int> =
    mapOf(
        TaskStatus.InProgress to 0,
        TaskStatus.InReview to 1,
        TaskStatus.Todo to 2,
        TaskStatus.Backlog to 3,
        TaskStatus.Done to 4,
        TaskStatus.Closed to 5,
        TaskStatus.Unknown to 6,
    )

/**
 * The groups of a conversation's Tasks section (raft-design tasks.md "Tasks beside a conversation":
 * the work that is moving, then what waits, then what is over): In Progress, Todo, Backlog, Done,
 * Closed (with legacy In Review after In Progress and Unknown last, if present). The big Tasks
 * tab's list keeps the board order.
 */
fun List<TasksBoardColumn>.inConversationSectionOrder(): List<TasksBoardColumn> =
    sortedBy { ConversationSectionStatusOrder[it.status] ?: Int.MAX_VALUE }

/** A DM peer as task lists and filters name it (`@martin`, web `dmPeerLabel` slock #17709). */
@RaftCoreInternalApi fun dmPeerLabel(peerName: String): String =
    "@${peerName.trim().removePrefix("@")}"

/**
 * Where a task lives (`#channel`, or `@peer` for a DM task; web `taskConversationLabel` slock #17709).
 * For a DM task, prefers [dmPeerName] resolved from the viewer's local DM list, falling back to
 * `channelName` as `@<name>` when the local DM list does not hold it yet.
 */
fun TaskSummary.tasksSourceLabel(dmPeerName: String? = null): String? {
    if (channelType.equals("dm", ignoreCase = true)) {
        val peer =
            dmPeerName?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() }
                ?: channelName?.trim()?.removePrefix("@")?.removePrefix("#")?.takeIf { it.isNotBlank() }
                ?: return null
        return "@$peer"
    }
    val clean = channelName?.trim()?.removePrefix("#")?.takeIf { it.isNotBlank() } ?: return null
    return "#$clean"
}

fun TaskSummary.tasksDisplayTitle(): String {
    val numberLabel = taskNumber?.let { "#$it" }
    val meaningfulTitle = title.tasksMeaningfulTitle(taskNumber)
    return when {
        numberLabel != null && meaningfulTitle != null -> "$numberLabel $meaningfulTitle"
        numberLabel != null -> "Task $numberLabel"
        meaningfulTitle != null -> meaningfulTitle
        else -> "Task"
    }
}

fun TaskSummary.tasksAssigneeDisplayName(): String? {
    val profile = assignee ?: return null
    return profile.displayName
        .trim()
        .takeIf { it.isNotBlank() }
        ?.takeUnless { it.isUuidLike() }
        ?.takeUnless { profile.id.value == it }
}

@RaftCoreInternalApi fun MemberProfile.tasksIdentityFilterId(): String =
    "${kind.tasksIdentityFilterPrefix()}:${id.value}"

private fun MemberKind.tasksIdentityFilterPrefix(): String =
    when (this) {
        MemberKind.Agent -> "agent"
        MemberKind.Human -> "user"
        MemberKind.System -> "system"
        MemberKind.External -> "external"
    }

@RaftCoreInternalApi enum class TaskStatusUpdateSkipReason(val logValue: String) {
    AlreadyCurrent("already_current"),
    StaleTaskStatus("stale_task_status")
}

@RaftCoreInternalApi fun TasksUiState.taskStatusUpdateSkipReason(
    task: TaskSummary,
    requestedStatus: TaskStatus
): TaskStatusUpdateSkipReason? {
    val currentTask = currentTaskSummary(task.id.value) ?: return null
    return when {
        currentTask.status == requestedStatus -> TaskStatusUpdateSkipReason.AlreadyCurrent
        currentTask.status != task.status -> TaskStatusUpdateSkipReason.StaleTaskStatus
        else -> null
    }
}

@RaftCoreInternalApi enum class TaskAssignSkipReason(val logValue: String) {
    AlreadyCurrent("already_current"),
    StaleTaskAssignee("stale_task_assignee"),
}

/**
 * Assignee twin of [taskStatusUpdateSkipReason]. A task missing from the current
 * projection is not skipped here (same as status): the caller treats it as
 * `tasks_local_projection_missing`.
 */
@RaftCoreInternalApi fun TasksUiState.taskAssignUpdateSkipReason(
    task: TaskSummary,
    requestedAssignee: MemberProfile?
): TaskAssignSkipReason? {
    val currentTask = currentTaskSummary(task.id.value) ?: return null
    val sameAssignee =
        currentTask.assignee?.id == requestedAssignee?.id &&
            (currentTask.assignee != null) == (requestedAssignee != null)
    return when {
        sameAssignee -> TaskAssignSkipReason.AlreadyCurrent
        currentTask.assignee?.id != task.assignee?.id -> TaskAssignSkipReason.StaleTaskAssignee
        else -> null
    }
}

@RaftCoreInternalApi fun TasksUiState.currentTaskSummary(taskId: String): TaskSummary? =
    (loadState as? ScreenLoadState.Content)
        ?.data
        ?.tasks
        ?.firstOrNull { it.matchesTaskKey(taskId) }

fun TasksUiState.withLoading(filter: TaskStatus? = selectedFilter): TasksUiState =
    if (loadState is ScreenLoadState.Content) {
        copy(
            selectedFilter = filter,
            navigationErrorCode = null,
            refreshing = true
        )
    } else {
        copy(
            loadState = ScreenLoadState.Loading,
            selectedFilter = filter,
            navigationErrorCode = null,
            refreshing = false
        )
    }

fun TasksUiState.withRefreshFailure(errorCode: String): TasksUiState =
    copy(
        refreshing = false,
        statusUpdateErrorCode = errorCode
    )

fun TasksUiState.withTaskStatusUpdating(
    taskId: String,
    nextStatus: TaskStatus
): TasksUiState {
    val contentState = loadState as? ScreenLoadState.Content
    val nextUpdatingIds = statusUpdatingTaskIds + taskId
    return if (contentState != null) {
        copy(
            loadState =
                ScreenLoadState.Content(
                    contentState.data.withTaskStatus(taskId = taskId, status = nextStatus)
                ),
            navigationErrorCode = null,
            statusUpdatingTaskIds = nextUpdatingIds,
            statusUpdateErrorCode = null
        )
    } else {
        copy(
            navigationErrorCode = null,
            statusUpdatingTaskIds = nextUpdatingIds,
            statusUpdateErrorCode = null
        )
    }
}

fun TasksUiState.withTaskStatusUpdateSuccess(task: TaskSummary): TasksUiState {
    val contentState = loadState as? ScreenLoadState.Content
    return copy(
        loadState =
            if (contentState != null) {
                ScreenLoadState.Content(contentState.data.withTask(task))
            } else {
                loadState
            },
        statusUpdatingTaskIds = statusUpdatingTaskIds - task.id.value,
        statusUpdateErrorCode = null
    )
}

fun TasksUiState.withTaskStatusUpdateFailure(
    previousTask: TaskSummary,
    errorCode: String
): TasksUiState {
    val contentState = loadState as? ScreenLoadState.Content
    return copy(
        loadState =
            if (contentState != null) {
                ScreenLoadState.Content(contentState.data.withTask(previousTask))
            } else {
                loadState
            },
        statusUpdatingTaskIds = statusUpdatingTaskIds - previousTask.id.value,
        statusUpdateErrorCode = errorCode
    )
}

fun TasksUiState.withTaskAssignUpdateSuccess(task: TaskSummary): TasksUiState {
    val contentState = loadState as? ScreenLoadState.Content
    return copy(
        loadState =
            if (contentState != null) {
                ScreenLoadState.Content(contentState.data.withTask(task))
            } else {
                loadState
            },
        assignUpdatingTaskIds = assignUpdatingTaskIds - task.id.value,
        statusUpdateErrorCode = null
    )
}

fun TasksUiState.withTaskAssignUpdateFailure(
    previousTask: TaskSummary,
    errorCode: String
): TasksUiState {
    val contentState = loadState as? ScreenLoadState.Content
    return copy(
        loadState =
            if (contentState != null) {
                ScreenLoadState.Content(contentState.data.withTask(previousTask))
            } else {
                loadState
            },
        assignUpdatingTaskIds = assignUpdatingTaskIds - previousTask.id.value,
        statusUpdateErrorCode = errorCode
    )
}

private fun TasksUiState.withTaskMutationCancelled(
    taskId: String,
    restoredTask: TaskSummary?,
    isAssign: Boolean,
): TasksUiState {
    val contentState = loadState as? ScreenLoadState.Content
    return copy(
        loadState =
            if (contentState != null && restoredTask != null) {
                ScreenLoadState.Content(contentState.data.withTask(restoredTask))
            } else {
                loadState
            },
        statusUpdatingTaskIds = if (isAssign) statusUpdatingTaskIds else statusUpdatingTaskIds - taskId,
        assignUpdatingTaskIds = if (isAssign) assignUpdatingTaskIds - taskId else assignUpdatingTaskIds,
    )
}

fun TaskSnapshot.toTasksContent(): TasksContent =
    TasksContent(
        summaryCounts = summaryCounts.takeIf { it.isNotEmpty() } ?: tasks.summaryCounts(),
        tasks = tasks
    )

private fun SharedTasksProjectionSlice.toTasksDataResultOrNull(filter: TaskFilter): DataResult<TaskSnapshot>? {
    if (status != SharedTasksDataStoreStatus.Loaded) return null
    val filteredTasks =
        tasks.filter { task ->
            filter.statuses.isEmpty() || task.status in filter.statuses
        }
    return if (filteredTasks.isEmpty()) {
        DataResult.Empty(EmptyReason.NoTasks)
    } else {
        DataResult.Content(
            TaskSnapshot(
                tasks = filteredTasks,
                summaryCounts = filteredTasks.summaryCounts()
            )
        )
    }
}

private fun TasksContent.withTask(task: TaskSummary): TasksContent {
    val nextTasks =
        if (tasks.any { it.id == task.id }) {
            tasks.map { current -> if (current.id == task.id) task else current }
        } else {
            tasks + task
        }
    return copy(tasks = nextTasks, summaryCounts = nextTasks.summaryCounts())
}

private fun TasksContent.withTaskStatus(
    taskId: String,
    status: TaskStatus
): TasksContent {
    val nextTasks =
        tasks.map { task ->
            if (task.matchesTaskKey(taskId)) task.copy(status = status) else task
        }
    return copy(tasks = nextTasks, summaryCounts = nextTasks.summaryCounts())
}

/** Optimistic in-place assignee copy mirroring [withTaskStatus]. */
private fun TasksContent.withTaskAssignee(
    taskId: String,
    assignee: MemberProfile?
): TasksContent {
    val nextTasks =
        tasks.map { task ->
            if (task.matchesTaskKey(taskId)) task.copy(assignee = assignee) else task
        }
    return copy(tasks = nextTasks, summaryCounts = nextTasks.summaryCounts())
}

/**
 * Assignee twin of [withTaskStatusUpdating]: optimistic projection plus the same
 * per-card busy/error slots (a task has at most one in-flight mutation).
 */
fun TasksUiState.withTaskAssignUpdating(
    taskId: String,
    assignee: MemberProfile?
): TasksUiState {
    val contentState = loadState as? ScreenLoadState.Content
    val nextUpdatingIds = assignUpdatingTaskIds + taskId
    return if (contentState != null) {
        copy(
            loadState =
                ScreenLoadState.Content(
                    contentState.data.withTaskAssignee(taskId = taskId, assignee = assignee)
                ),
            navigationErrorCode = null,
            assignUpdatingTaskIds = nextUpdatingIds,
            statusUpdateErrorCode = null
        )
    } else {
        copy(
            navigationErrorCode = null,
            assignUpdatingTaskIds = nextUpdatingIds,
            statusUpdateErrorCode = null
        )
    }
}

private fun TaskSummary.matchesTaskKey(taskId: String): Boolean {
    val key = taskId.trim().takeIf { it.isNotBlank() } ?: return false
    return id.value == key ||
        messageId?.value == key ||
        taskNumber?.toString() == key
}

fun List<TaskSummary>.summaryCounts(): Map<TaskStatus, Int> =
    mutableMapOf<TaskStatus, Int>()
        .also { counts ->
            TaskStatus.entries.forEach { status -> counts[status] = 0 }
            forEach { task ->
                counts[task.status] = (counts[task.status] ?: 0) + 1
            }
        }

private fun String.tasksMeaningfulTitle(taskNumber: Int?): String? {
    val trimmed = trim()
    if (trimmed.isBlank()) return null
    val number = taskNumber ?: return trimmed
    val withoutNumberPrefix = trimmed.withoutTaskNumberPrefix(number)
    if (withoutNumberPrefix.isNotBlank() && withoutNumberPrefix != trimmed) return withoutNumberPrefix
    val placeholders =
        setOf(
            "#$number",
            number.toString(),
            "task #$number",
            "task $number"
        )
    return trimmed.takeUnless { it.lowercase() in placeholders }
}

private fun String.withoutTaskNumberPrefix(number: Int): String {
    var index = 0
    index = skipWhitespace(index)
    val lower = lowercase()
    if (lower.startsWith("task", index)) {
        index += "task".length
        index = skipWhitespace(index)
    }
    if (getOrNull(index) == '#') {
        index += 1
    }
    val numberStart = index
    while (index < length && this[index].isDigit()) {
        index += 1
    }
    if (numberStart == index) return trim()
    if (substring(numberStart, index).toIntOrNull() != number) return trim()
    index = skipWhitespace(index)
    if (getOrNull(index) in setOf('-', ':', '：', ',', '，')) {
        index += 1
    }
    index = skipWhitespace(index)
    return substring(index).trim()
}

private fun String.skipWhitespace(start: Int): Int {
    var index = start
    while (index < length && this[index].isWhitespace()) {
        index += 1
    }
    return index
}

private fun String.isUuidLike(): Boolean {
    val trimmed = trim()
    if (trimmed.length != 36) return false
    val dashPositions = setOf(8, 13, 18, 23)
    return trimmed.withIndex().all { (index, char) ->
        if (index in dashPositions) {
            char == '-'
        } else {
            char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F'
        }
    }
}
