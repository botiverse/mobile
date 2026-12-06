package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import build.raft.app.RaftTaskConversationChannelKind
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.base.BridgeModule
import build.raft.app.compat.ui.collectAsStateWhileStarted
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.SharedTasksDataSource
import build.raft.app.data.SharedTasksDataStore
import build.raft.app.data.SharedTasksProjectionSlice
import build.raft.app.data.SharedTasksScope
import build.raft.app.data.StoredAuthSession
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskStatus
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Skip redundant warm `GET /api/tasks/channel/:id` refetches when an authoritative channel
 * snapshot was already loaded recently; live realtime events and incremental sync keep the
 * projection current in between, and canonical conflicts bypass this window immediately.
 */
internal val THREAD_TASKS_PROJECTION_FRESH_WINDOW: Duration = 60.seconds

/** What the page's task projection hands back to it: the collected slices and what it derives from them. */
internal class ThreadRouteTaskProjection(
    val taskProjectionSliceState: State<SharedTasksProjectionSlice>,
    val serverTaskProjectionSliceState: State<SharedTasksProjectionSlice>,
    val markdownTaskContextProjectionSliceState: State<SharedTasksProjectionSlice>,
    val markdownTaskStatuses: Map<Int, TaskStatus>?,
    val markdownTaskRefStatuses: Map<String, TaskStatus>,
    val linkedTasksProjection: ThreadLinkedTasksProjection,
)

/**
 * The page's task projection: the linked-task references, the channel and server task slices, the
 * after-motion refresh, the markdown task context slice and its load, and the statuses and linked
 * tasks derived from them. Called every composition of the page from where this code stood, so its
 * remembers and effects keep their keys and their place; only the holder is new each time.
 */
@Composable
internal fun rememberThreadRouteTaskProjection(
    bridge: BridgeModule,
    tasksDataSource: SharedTasksDataSource,
    tasksDataStore: SharedTasksDataStore?,
    threadInstanceKey: String,
    timelineSlice: ThreadTimelineSlice,
    payload: RaftThreadScreenPayload,
    baseRenderedPayload: RaftThreadScreenPayload,
    currentSession: StoredAuthSession?,
    currentServerId: String?,
    taskProjectionOwnerIdentity: String?,
    taskChannelId: ChannelId?,
    markdownTaskContextChannelId: ChannelId?,
    selectedThreadTabState: State<RaftThreadTab>,
): ThreadRouteTaskProjection {
    val selectedThreadTab by selectedThreadTabState
    val taskProjectionReferences =
        remember(timelineSlice) {
            timelineSlice.threadLinkedTaskReferences()
        }
    val markdownTaskContextChannelName =
        baseRenderedPayload.title.takeUnless { payload.channelKind == RaftTaskConversationChannelKind }
    // Share one stable channel-projection subscription across Frame 1 -> Frame 2 when write access
    // resolves (`taskChannelId` flipping `null -> markdownTaskContextChannelId` on reply threads),
    // preventing a teardown/resubscribe CancellationException Throw and redundant projection churn.
    val primaryChannelProjectionId =
        taskChannelId
            ?: markdownTaskContextChannelId?.takeIf { markdownTaskContextChannelName == baseRenderedPayload.title }
    val initialPrimaryChannelProjectionSlice =
        remember(tasksDataStore, taskProjectionOwnerIdentity, currentServerId, primaryChannelProjectionId?.value, baseRenderedPayload.title) {
            val channelId = primaryChannelProjectionId
            if (tasksDataStore != null && channelId != null) {
                tasksDataStore.projectionForOwner(
                    expectedOwnerIdentity = taskProjectionOwnerIdentity,
                    serverId = currentServerId,
                    scope = SharedTasksScope.Channel(channelId),
                    channelName = baseRenderedPayload.title
                )
            } else {
                null
            } ?: SharedTasksProjectionSlice()
        }
    val primaryChannelProjectionState =
        if (tasksDataStore != null && primaryChannelProjectionId != null) {
            remember(
                tasksDataStore,
                currentServerId,
                primaryChannelProjectionId.value,
                baseRenderedPayload.title
            ) {
                tasksDataStore.channelProjectionFlow(
                    serverId = currentServerId,
                    channelId = primaryChannelProjectionId.value,
                    channelName = baseRenderedPayload.title
                )
            }.collectAsStateWhileStarted(initialPrimaryChannelProjectionSlice)
        } else {
            rememberUpdatedState(initialPrimaryChannelProjectionSlice)
        }
    val emptyTaskProjectionSlice = remember { SharedTasksProjectionSlice() }
    val taskProjectionSliceState =
        if (taskChannelId != null) {
            primaryChannelProjectionState
        } else {
            rememberUpdatedState(emptyTaskProjectionSlice)
        }
    val taskProjectionSlice by taskProjectionSliceState
    val initialServerTaskProjectionSlice =
        remember(tasksDataStore, taskProjectionOwnerIdentity, currentServerId) {
            tasksDataStore?.projectionForOwner(
                expectedOwnerIdentity = taskProjectionOwnerIdentity,
                serverId = currentServerId,
                scope = SharedTasksScope.Server
            ) ?: SharedTasksProjectionSlice()
        }
    val serverTaskProjectionSliceState =
        if (tasksDataStore != null) {
            remember(tasksDataStore, currentServerId) {
                tasksDataStore.projectionFlow(
                    serverId = currentServerId,
                    scope = SharedTasksScope.Server
                )
            }.collectAsStateWhileStarted(initialServerTaskProjectionSlice)
        } else {
            rememberUpdatedState(initialServerTaskProjectionSlice)
        }
    val serverTaskProjectionSlice by serverTaskProjectionSliceState
    var refreshedTaskProjectionChannelId by remember(threadInstanceKey, currentServerId) {
        mutableStateOf<String?>(null)
    }
    if (
        currentServerId != null &&
        taskChannelId != null &&
        tasksDataStore != null &&
        selectedThreadTab == RaftThreadTab.Chat &&
        shouldStartThreadTasksLoad(payload, taskChannelId)
    ) {
        ThreadAfterMotionEffect(
            currentServerId,
            taskChannelId.value,
            selectedThreadTab,
            payload.status,
            refreshedTaskProjectionChannelId
        ) {
            val currentPayload = payload.copy(selectedTab = selectedThreadTab.wireValue)
            if (
                !shouldRefreshThreadTasksProjection(
                    payload = currentPayload,
                    taskChannelId = taskChannelId,
                    refreshStarted = refreshedTaskProjectionChannelId == taskChannelId.value
                )
            ) {
                return@ThreadAfterMotionEffect
            }
            refreshedTaskProjectionChannelId = taskChannelId.value
            if (
                tasksDataStore.isExactChannelSnapshotFresh(
                    serverId = currentServerId,
                    channelId = taskChannelId,
                    maxAge = THREAD_TASKS_PROJECTION_FRESH_WINDOW,
                    expectedOwnerIdentity = taskProjectionOwnerIdentity,
                )
            ) {
                bridge.log(
                    "thread_tasks_projection_refresh_skipped_fresh threadId=${payload.sourceThreadId.orEmpty()} " +
                        "channelId=${taskChannelId.value} tasks=${taskProjectionSlice.tasks.size}"
                )
                return@ThreadAfterMotionEffect
            }
            bridge.log(
                "thread_tasks_projection_refresh_start threadId=${payload.sourceThreadId.orEmpty()} " +
                    "channelId=${taskChannelId.value} status=${taskProjectionSlice.status.name} " +
                    "exactLoaded=${taskProjectionSlice.isExactScopeLoaded}"
            )
            when (
                val result =
                    tasksDataStore.loadSnapshot(
                        serverId = currentServerId,
                        scope = SharedTasksScope.Channel(taskChannelId),
                        forceRefresh = true
                    ) {
                        tasksDataSource.loadChannelTasks(
                            serverId = ServerId(currentServerId),
                            channelId = taskChannelId,
                            priority = DataRequestPriority.Background
                        )
                    }
            ) {
                is DataResult.Content -> {
                    bridge.log(
                        "thread_tasks_projection_refresh_result result=content " +
                            "channelId=${taskChannelId.value} tasks=${result.data.tasks.size}"
                    )
                }
                is DataResult.Empty -> {
                    bridge.log(
                        "thread_tasks_projection_refresh_result result=empty " +
                            "channelId=${taskChannelId.value}"
                    )
                }
                is DataResult.Error ->
                    bridge.log(
                        "thread_tasks_projection_refresh_result result=error " +
                            "channelId=${taskChannelId.value} code=${result.error.code}"
                    )
                is DataResult.NoPermission ->
                    bridge.log(
                        "thread_tasks_projection_refresh_result result=no_permission " +
                            "channelId=${taskChannelId.value} code=${result.blocker.code}"
                    )
            }
        }
    }
    // The task context channel's tasks (Web `taskByChannelNumber` for `taskContextChannelId`). In a
    // task conversation that is the host channel, whose tasks [taskConversationTasksViewModel] loads.
    // On channels and reply threads `markdownTaskContextChannelId == primaryChannelProjectionId`, so
    // reuse `primaryChannelProjectionState` directly to avoid a duplicate flow collector or churn.
    val shareMarkdownTaskContextSlice =
        markdownTaskContextChannelId == primaryChannelProjectionId &&
            markdownTaskContextChannelName == baseRenderedPayload.title
    val markdownTaskContextProjectionSliceState =
        if (shareMarkdownTaskContextSlice) {
            primaryChannelProjectionState
        } else {
            val initialMarkdownTaskContextProjectionSlice =
                remember(
                    tasksDataStore,
                    taskProjectionOwnerIdentity,
                    currentServerId,
                    markdownTaskContextChannelId?.value,
                    markdownTaskContextChannelName
                ) {
                    val channelId = markdownTaskContextChannelId
                    if (tasksDataStore != null && channelId != null) {
                        tasksDataStore.projectionForOwner(
                            expectedOwnerIdentity = taskProjectionOwnerIdentity,
                            serverId = currentServerId,
                            scope = SharedTasksScope.Channel(channelId),
                            channelName = markdownTaskContextChannelName
                        )
                    } else {
                        null
                    } ?: SharedTasksProjectionSlice()
                }
            if (tasksDataStore != null && markdownTaskContextChannelId != null) {
                remember(
                    tasksDataStore,
                    currentServerId,
                    markdownTaskContextChannelId.value,
                    markdownTaskContextChannelName
                ) {
                    tasksDataStore.channelProjectionFlow(
                        serverId = currentServerId,
                        channelId = markdownTaskContextChannelId.value,
                        channelName = markdownTaskContextChannelName
                    )
                }.collectAsStateWhileStarted(initialMarkdownTaskContextProjectionSlice)
            } else {
                rememberUpdatedState(initialMarkdownTaskContextProjectionSlice)
            }
        }
    val markdownTaskContextProjectionSlice by markdownTaskContextProjectionSliceState
    // A reader without write access (or whose access is still resolving) has no [taskChannelId], so
    // nothing above loads the context channel's tasks; load them for its task refs once the push
    // slide settles so Frame 1 and transition frames stay free of background task-load churn.
    // Skip entirely when the exact channel snapshot is already fresh in memory (e.g. reply thread
    // opened from its parent channel whose 1,400 tasks are already loaded).
    if (
        currentServerId != null &&
        markdownTaskContextChannelId != null &&
        tasksDataStore != null &&
        shouldLoadMarkdownTaskContextTasks(
            payload = payload,
            contextChannelId = markdownTaskContextChannelId,
            taskChannelId = taskChannelId
        ) &&
        !tasksDataStore.isExactChannelSnapshotFresh(
            serverId = currentServerId,
            channelId = markdownTaskContextChannelId,
            maxAge = THREAD_TASKS_PROJECTION_FRESH_WINDOW,
            expectedOwnerIdentity = taskProjectionOwnerIdentity,
        )
    ) {
        ThreadAfterMotionEffect(currentServerId, markdownTaskContextChannelId.value, taskChannelId?.value, payload.status) {
            if (
                tasksDataStore.isExactChannelSnapshotFresh(
                    serverId = currentServerId,
                    channelId = markdownTaskContextChannelId,
                    maxAge = THREAD_TASKS_PROJECTION_FRESH_WINDOW,
                    expectedOwnerIdentity = taskProjectionOwnerIdentity,
                )
            ) {
                return@ThreadAfterMotionEffect
            }
            val result =
                tasksDataStore.loadSnapshot(
                    serverId = currentServerId,
                    scope = SharedTasksScope.Channel(markdownTaskContextChannelId),
                    forceRefresh = false
                ) {
                    tasksDataSource.loadChannelTasks(
                        serverId = ServerId(currentServerId),
                        channelId = markdownTaskContextChannelId,
                        priority = DataRequestPriority.Background
                    )
                }
            bridge.log(
                "thread_markdown_task_context_load channelId=${markdownTaskContextChannelId.value} " +
                    "result=${result::class.simpleName}"
            )
        }
    }
    val markdownTaskStatuses =
        remember(markdownTaskContextProjectionSlice, serverTaskProjectionSlice, markdownTaskContextChannelId) {
            threadMarkdownTaskStatusesByNumber(
                channelProjectionSlice = markdownTaskContextProjectionSlice,
                serverProjectionSlice = serverTaskProjectionSlice,
                currentChannelId = markdownTaskContextChannelId?.value,
                loaded = threadMarkdownTaskSourceLoaded(markdownTaskContextProjectionSlice, serverTaskProjectionSlice)
            )
        }
    val markdownTaskRefStatuses =
        remember(taskProjectionSlice, serverTaskProjectionSlice, payload.dmPeerName, payload.surfaceKind, payload.channelKind) {
            threadMarkdownTaskRefStatuses(
                channelProjectionSlice = taskProjectionSlice,
                serverProjectionSlice = serverTaskProjectionSlice,
                currentDirectMessagePeerName =
                    payload.dmPeerName.takeIf {
                        payload.surfaceKind == RaftThreadSurfaceKind.DirectMessage || payload.channelKind == "dm"
                    }
            )
        }
    val sourceTaskListsEnabled = payload.supportsChannelTasks()
    val sourceTaskLists =
        remember(taskProjectionSlice, sourceTaskListsEnabled) {
            if (sourceTaskListsEnabled) {
                taskProjectionSlice.threadLookup.sourceTaskListsByMessageId
            } else {
                emptyMap()
            }
        }
    val linkedTasksProjection =
        remember(
            taskProjectionSlice,
            serverTaskProjectionSlice,
            taskProjectionReferences,
            sourceTaskLists,
            currentSession?.user?.id
        ) {
            threadLinkedTasksProjection(
                channelProjectionSlice = taskProjectionSlice,
                serverProjectionSlice = serverTaskProjectionSlice,
                references = taskProjectionReferences
            ).copy(
                sourceTaskLists = sourceTaskLists,
                viewerUserId = currentSession?.user?.id
            )
        }
    return ThreadRouteTaskProjection(
        taskProjectionSliceState = taskProjectionSliceState,
        serverTaskProjectionSliceState = serverTaskProjectionSliceState,
        markdownTaskContextProjectionSliceState = markdownTaskContextProjectionSliceState,
        markdownTaskStatuses = markdownTaskStatuses,
        markdownTaskRefStatuses = markdownTaskRefStatuses,
        linkedTasksProjection = linkedTasksProjection,
    )
}
