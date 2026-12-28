package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import build.raft.app.HomeMessageOpenRequest
import build.raft.app.MemberDetailIdentity
import build.raft.app.RaftAgentStatusResolver
import build.raft.app.RaftBackHandler
import build.raft.app.RaftTimeContextProvider
import build.raft.app.TaskConversationHeadRoute
import build.raft.app.TaskConversationHeadRow
import build.raft.app.TaskConversationHeaderChrome
import build.raft.app.TaskHeadEdits
import build.raft.app.TaskHeadPerson
import build.raft.app.TaskHeadPlacement
import build.raft.app.TaskHeadScrollState
import build.raft.app.base.BridgeModule
import build.raft.app.canBeDeletedBy
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.ScreenError
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedConversationIdentityProvider
import build.raft.app.data.SharedServerChannelMembersSlice
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.SharedTasksRouteIntent
import build.raft.app.data.SharedTasksViewModel
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.TaskAfterUpdateResult
import build.raft.app.data.TaskAmendPatch
import build.raft.app.data.TaskAmendResult
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationDetailsViewModel
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.TaskConversationHeaderViewModel
import build.raft.app.data.TasksUiState
import build.raft.app.data.canEditTaskAfter
import build.raft.app.data.canWriteTasksInChannel
import build.raft.app.data.isAgentLoungeSlug
import build.raft.app.data.taskHeadSourceMessageId
import build.raft.app.data.toSharedConversationDirectoryState
import build.raft.app.data.valueOrNull
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.parseConversationKindOrNull
import build.raft.app.rememberChannelDisplay
import build.raft.app.rememberTaskConversationHeadRow
import build.raft.app.rememberTaskDependenciesWriteEnabled
import build.raft.app.settings.buildAppShellThreadPayload
import build.raft.app.taskChannelOpenRequest
import build.raft.app.taskConversationHeaderChrome
import build.raft.app.taskEarlierDiscussionOpenRequest
import build.raft.app.taskHeadAmend
import build.raft.app.taskHeadDelete
import build.raft.app.taskViewInChannelAnchor
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The task conversation's head: the task channel's members and whether the reader may write it, the
 * way out to a place in that channel, the head's scroll state and Back handler, the top bar's chrome
 * and the head as the bar, the pull-down and the first row. Called every composition of the page's
 * feature slots from where this code stood, so its remembers and its Back handler keep their keys
 * and their place; only the holder is new each time. The page's keyboard inset comes as its
 * `State` and is read live by the head, as before.
 */
internal class ThreadTaskConversationHead(
    val taskHeadScrollState: TaskHeadScrollState,
    val taskConversationChrome: TaskConversationHeaderChrome?,
    val taskConversationBar: (@Composable () -> Unit)?,
    val taskConversationFloat: (@Composable () -> Unit)?,
    val taskConversationHeadRow: TaskConversationHeadRow,
    val canWriteChannel: Boolean = true,
)

@Immutable
private data class TaskConversationDirectorySnapshot(
    val canWriteChannel: Boolean = true,
    val dmPeerMemberId: MemberId? = null,
    val dmFallbackTitle: String? = null,
    val channelName: String? = null,
)

private fun extractTaskConversationDirectorySnapshot(
    directory: SharedConversationDirectoryState,
    serverId: ServerId,
    parentChannelId: ChannelId?,
    dmTaskChannelId: ChannelId?,
): TaskConversationDirectorySnapshot {
    val writable =
        if (parentChannelId == null) {
            true
        } else {
            directory.canWriteTasksInChannel(serverId, parentChannelId)
        }
    val parentChannelProjection =
        parentChannelId
            ?.let { directory.resolve(it.value) }
            ?.takeIf { it.serverId == serverId.value && it.conversationKind != ConversationKind.DirectMessage }
    val liveChannelName =
        parentChannelProjection
            ?.title
            ?.trim()
            ?.removePrefix("#")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != parentChannelProjection.canonicalChannelId }
    val dmProjection =
        dmTaskChannelId
            ?.let { directory.resolve(it.value) }
            ?.takeIf { it.serverId == serverId.value && it.conversationKind == ConversationKind.DirectMessage }
    val dmFallbackTitle =
        dmProjection
            ?.title
            ?.trim()
            ?.removePrefix("@")
            ?.takeIf { it.isNotEmpty() && it != dmProjection.canonicalChannelId }
    return TaskConversationDirectorySnapshot(
        canWriteChannel = writable,
        dmPeerMemberId = dmProjection?.peerIdentity?.memberId,
        dmFallbackTitle = dmFallbackTitle,
        channelName = liveChannelName,
    )
}

@Immutable
internal data class ThreadTaskHeadRenderSnapshot(
    val task: TaskSummary,
    val headerState: TaskConversationHeaderState,
    val detailsState: TaskConversationDetailsState,
    val statusUpdating: Boolean,
    val membersSlice: SharedServerChannelMembersSlice,
    val timeContext: RaftTimeContext,
    val editable: Boolean,
    val canWriteChannel: Boolean,
    val serverId: String?,
    val viewerUserId: String?,
    val agentStatusResolver: RaftAgentStatusResolver?,
    val boardTasks: List<TaskSummary> = emptyList(),
    val boardLoaded: Boolean = false,
    val taskDependenciesWriteEnabled: Boolean = false,
)

/**
 * Holds the task head's reactive snapshot separately from volatile page inputs (`renderedThread`,
 * `renderedTimelineSlice`, keyboard inset, and unrelated channel task list refreshes) so message
 * arrivals, streaming updates, and keyboard animations do not invalidate `FirstRow` or `PullDown`.
 */
@Stable
internal class ThreadTaskHeadHost(
    val scrollState: TaskHeadScrollState,
    private val snapshotState: State<ThreadTaskHeadRenderSnapshot?>,
    private val keyboardUpState: State<Boolean>,
    private val hasTasksViewModelState: State<Boolean>,
) {
    var onUpdateStatus: (TaskSummary, TaskStatus) -> Unit = { _, _ -> }
    var onMoveToBacklog: (TaskSummary, String?) -> Unit = { _, _ -> }
    var onAssign: (TaskSummary, MemberProfile?) -> Unit = { _, _ -> }
    var onAssignWithReason: (TaskSummary, MemberProfile?, String?) -> Unit = { _, _, _ -> }
    var onAssignWithAnswers: (TaskSummary, MemberProfile?, String?, List<String>) -> Unit = { _, _, _, _ -> }
    var onOpenSource: (TaskSummary) -> Unit = {}
    var onOpenCreator: (TaskHeadPerson) -> Unit = {}
    var onOpenEarlierDiscussion: (TaskSummary, TaskConversationDetailsState) -> Unit = { _, _ -> }
    var onRetryHistory: () -> Unit = {}
    var onAmend: (suspend (TaskSummary, TaskAmendPatch, Long?) -> TaskAmendResult)? = null
    var onDelete: (suspend (TaskSummary) -> ScreenError?)? = null
    var onUpdateAfter: (suspend (TaskSummary, List<Int>, List<Int>) -> TaskAfterUpdateResult)? = null
    var onOpenDependencyTask: ((TaskSummary) -> Unit)? = null
    var onRequestBoardTasks: (() -> Unit)? = null
    var onOpenAssigneeProfile: (TaskHeadPerson) -> Unit = {}

    val dispatchUpdateStatus: (TaskStatus) -> Unit = { status ->
        snapshotState.value?.task?.let { onUpdateStatus(it, status) }
    }
    val dispatchMoveToBacklog: (String?) -> Unit = { reason ->
        snapshotState.value?.task?.let { onMoveToBacklog(it, reason) }
    }
    val dispatchAssign: (MemberProfile?) -> Unit = { member ->
        snapshotState.value?.task?.let { onAssign(it, member) }
    }
    val dispatchAssignWithReason: (MemberProfile?, String?) -> Unit = { member, reason ->
        snapshotState.value?.task?.let { onAssignWithReason(it, member, reason) }
    }
    val dispatchAssignWithAnswers: (MemberProfile?, String?, List<String>) -> Unit = { member, reason, answers ->
        snapshotState.value?.task?.let { onAssignWithAnswers(it, member, reason, answers) }
    }
    val dispatchOpenSource: () -> Unit = {
        snapshotState.value?.task?.let { onOpenSource(it) }
    }
    val dispatchOpenCreator: (TaskHeadPerson) -> Unit = { person ->
        onOpenCreator(person)
    }
    val dispatchOpenEarlierDiscussion: () -> Unit = {
        val current = snapshotState.value
        if (current != null) onOpenEarlierDiscussion(current.task, current.detailsState)
    }
    val dispatchRetryHistory: () -> Unit = {
        onRetryHistory()
    }
    val dispatchAmend: suspend (TaskAmendPatch, Long?) -> TaskAmendResult = { patch, expectedRevision ->
        val currentTask = snapshotState.value?.task
        val editingTaskId = scrollState.edit.taskId
        when {
            currentTask == null ->
                TaskAmendResult.Failed(ScreenError(code = "task_head_no_store", retryable = false, traceId = null))
            editingTaskId != null && currentTask.id != editingTaskId ->
                TaskAmendResult.Failed(ScreenError(code = "task_head_task_changed", retryable = false, traceId = null))
            else ->
                onAmend?.invoke(currentTask, patch, expectedRevision)
                    ?: TaskAmendResult.Failed(ScreenError(code = "task_head_no_store", retryable = false, traceId = null))
        }
    }
    private suspend fun dispatchDeleteForTask(expectedTaskId: TaskId): ScreenError? {
        val currentTask = snapshotState.value?.task
            ?: return ScreenError(code = "task_head_no_store", retryable = false, traceId = null)
        if (currentTask.id != expectedTaskId) {
            return ScreenError(code = "task_head_task_changed", retryable = false, traceId = null)
        }
        val handler = onDelete
            ?: return ScreenError(code = "task_head_no_store", retryable = false, traceId = null)
        return handler(currentTask)
    }
    val dispatchOpenAssigneeProfile: (TaskHeadPerson) -> Unit = { person ->
        onOpenAssigneeProfile(person)
    }
    val dispatchUpdateAfter: suspend (List<Int>, List<Int>) -> TaskAfterUpdateResult = { add, remove ->
        val currentTask = snapshotState.value?.task
        if (currentTask == null) {
            TaskAfterUpdateResult.Failed(ScreenError(code = "task_head_no_store", retryable = false, traceId = null))
        } else {
            onUpdateAfter?.invoke(currentTask, add, remove)
                ?: TaskAfterUpdateResult.Failed(ScreenError(code = "task_head_no_store", retryable = false, traceId = null))
        }
    }
    val dispatchOpenDependencyTask: (TaskSummary) -> Unit = { target ->
        onOpenDependencyTask?.invoke(target)
    }
    val dispatchRequestBoardTasks: () -> Unit = {
        onRequestBoardTasks?.invoke()
    }

    @Composable
    fun Render(placement: TaskHeadPlacement) {
        val current = snapshotState.value ?: return
        val hasStore = hasTasksViewModelState.value
        if (placement == TaskHeadPlacement.Page) {
            val expectedTaskId = current.task.id
            val deleteAction: (suspend () -> ScreenError?)? =
                if (hasStore) {
                    remember(this, expectedTaskId) { { dispatchDeleteForTask(expectedTaskId) } }
                } else {
                    null
                }
            TaskConversationHeadRoute(
                task = current.task,
                state = current.headerState,
                details = current.detailsState,
                statusUpdating = current.statusUpdating,
                assigneeCandidates = current.membersSlice.members,
                timeContext = current.timeContext,
                onUpdateStatus = dispatchUpdateStatus,
                onAssign = dispatchAssign,
                onOpenSource = dispatchOpenSource,
                onOpenEarlierDiscussion = dispatchOpenEarlierDiscussion,
                scrollState = scrollState,
                // Typing on a phone: the pulled-down head goes back up. Read only by Page placement.
                keyboardUp = keyboardUpState.value,
                editable = current.editable,
                canWriteChannel = current.canWriteChannel,
                placement = TaskHeadPlacement.Page,
                onDelete = deleteAction,
                boardTasks = current.boardTasks,
                boardLoaded = current.boardLoaded,
                taskDependenciesWriteEnabled = current.taskDependenciesWriteEnabled,
                onUpdateAfter = if (hasStore) dispatchUpdateAfter else null,
                onRequestBoardTasks = dispatchRequestBoardTasks,
            )
            return
        }
        TaskConversationHeadRoute(
            task = current.task,
            state = current.headerState,
            details = current.detailsState,
            statusUpdating = current.statusUpdating,
            assigneeCandidates = current.membersSlice.members,
            timeContext = current.timeContext,
            onUpdateStatus = dispatchUpdateStatus,
            onMoveToBacklog = dispatchMoveToBacklog,
            onAssign = dispatchAssign,
            onAssignWithReason = dispatchAssignWithReason,
            onAssignWithAnswers = dispatchAssignWithAnswers,
            onOpenSource = dispatchOpenSource,
            onOpenCreator = dispatchOpenCreator,
            onOpenEarlierDiscussion = dispatchOpenEarlierDiscussion,
            scrollState = scrollState,
            keyboardUp = false,
            onRetryHistory = dispatchRetryHistory,
            editable = current.editable,
            canWriteChannel = current.canWriteChannel,
            placement = placement,
            serverId = current.serverId,
            onAmend = if (hasStore) dispatchAmend else null,
            onDelete = null,
            viewerUserId = current.viewerUserId,
            agentStatusResolver = current.agentStatusResolver,
            onOpenAssigneeProfile = dispatchOpenAssigneeProfile,
            boardTasks = current.boardTasks,
            boardLoaded = current.boardLoaded,
            taskDependenciesWriteEnabled = current.taskDependenciesWriteEnabled,
            onUpdateAfter = if (hasStore) dispatchUpdateAfter else null,
            onOpenDependencyTask = dispatchOpenDependencyTask,
            onRequestBoardTasks = dispatchRequestBoardTasks,
        )
    }
}

/** The task conversation's head: see [ThreadTaskConversationHead]. */
@Composable
internal fun rememberThreadTaskConversationHead(
    bridge: BridgeModule,
    currentSession: StoredAuthSession?,
    currentServerId: String?,
    serverMembersStore: SharedServerMembersStore?,
    conversationIdentityProvider: SharedConversationIdentityProvider?,
    renderedThread: RaftThreadScreenPayload,
    renderedTimelineSlice: ThreadTimelineSlice,
    timeContextProvider: RaftTimeContextProvider,
    agentStatusResolver: RaftAgentStatusResolver,
    unableToOpenTaskLabel: String,
    onOpenThreadPayload: (RaftThreadScreenPayload) -> Unit,
    onOpenMemberProfile: (RaftThreadScreenPayload, ThreadTimelineSlice, MemberDetailIdentity) -> Unit,
    adaptivePageKeyboardInsetDpState: State<Float>,
    taskConversationId: ChannelId?,
    taskConversationHeaderViewModel: TaskConversationHeaderViewModel?,
    taskConversationHeaderState: TaskConversationHeaderState?,
    taskConversationParentChannelId: ChannelId?,
    taskConversationTasksViewModel: SharedTasksViewModel?,
    taskConversationTasksState: TasksUiState?,
    taskConversationTask: TaskSummary?,
    taskConversationDetailsViewModel: TaskConversationDetailsViewModel?,
    taskConversationDetailsState: TaskConversationDetailsState,
    onOpenTaskSummary: ((TaskSummary, String) -> Unit)? = null,
): ThreadTaskConversationHead {
    val adaptivePageKeyboardUp by remember(adaptivePageKeyboardInsetDpState) {
        derivedStateOf { adaptivePageKeyboardInsetDpState.value > 0f }
    }
    // Task v2: the task channel's people and agents for the assignee picker (web
    // `useChannelMembers(task.channelId)`); a task conversation has no members of its own.
    val taskConversationMembersServerId = currentServerId?.let(::ServerId)
    val isTaskConversation = taskConversationId != null
    val taskConversationMembersSlice =
        if (
            isTaskConversation &&
            serverMembersStore != null &&
            taskConversationMembersServerId != null &&
            taskConversationParentChannelId != null
        ) {
            ThreadAfterMotionEffect(serverMembersStore, taskConversationMembersServerId, taskConversationParentChannelId) {
                serverMembersStore.loadChannelMembers(
                    taskConversationMembersServerId,
                    taskConversationParentChannelId,
                    DataRequestPriority.Visible,
                )
            }
            remember(serverMembersStore, taskConversationMembersServerId, taskConversationParentChannelId) {
                serverMembersStore.channelMemberSliceFlow(taskConversationMembersServerId, taskConversationParentChannelId)
            }.collectAsState(
                serverMembersStore.currentChannelMemberSlice(
                    taskConversationMembersServerId,
                    taskConversationParentChannelId,
                )
            ).value
        } else {
            remember(currentServerId, taskConversationParentChannelId?.value) {
                SharedServerChannelMembersSlice(
                    serverId = currentServerId,
                    channelId = taskConversationParentChannelId?.value.orEmpty(),
                )
            }
        }
    // Narrow the server-wide directory stream to ONLY the parent channel's write flag and optional
    // DM peer projection metadata so unread/seq updates on other channels do not recompose the page.
    val dmTaskChannelId =
        taskConversationTask?.channelId?.takeIf {
            parseConversationKindOrNull(taskConversationTask.channelType) == ConversationKind.DirectMessage
        }
    val taskConversationDirectorySnapshot =
        if (isTaskConversation && conversationIdentityProvider != null && taskConversationMembersServerId != null) {
            val initialSnapshot =
                remember(conversationIdentityProvider, taskConversationMembersServerId, taskConversationParentChannelId, dmTaskChannelId) {
                    val parentProjection =
                        taskConversationParentChannelId?.let {
                            conversationIdentityProvider.resolveProjection(taskConversationMembersServerId, it.value)
                        }
                    val dmProjection =
                        dmTaskChannelId?.let {
                            conversationIdentityProvider.resolveProjection(taskConversationMembersServerId, it.value)
                        }
                    val seedDirectory =
                        listOfNotNull(parentProjection, dmProjection)
                            .distinctBy { it.canonicalChannelId }
                            .toSharedConversationDirectoryState()
                    extractTaskConversationDirectorySnapshot(
                        directory = seedDirectory,
                        serverId = taskConversationMembersServerId,
                        parentChannelId = taskConversationParentChannelId,
                        dmTaskChannelId = dmTaskChannelId,
                    )
                }
            remember(conversationIdentityProvider, taskConversationMembersServerId, taskConversationParentChannelId, dmTaskChannelId) {
                conversationIdentityProvider.observeServer(taskConversationMembersServerId)
                    .map { directory ->
                        extractTaskConversationDirectorySnapshot(
                            directory = directory,
                            serverId = taskConversationMembersServerId,
                            parentChannelId = taskConversationParentChannelId,
                            dmTaskChannelId = dmTaskChannelId,
                        )
                    }
                    .distinctUntilChanged()
            }.collectAsState(initialSnapshot).value
        } else {
            remember { TaskConversationDirectorySnapshot() }
        }
    // Web canWriteTasksInChannel (slock #15155): status, assignee, title / description edit and
    // Delete only where the reader may write the task's channel (joined, not archived). A channel
    // this page does not know stays writable; the server refuses with its sentence and trace id.
    val taskConversationChannelWritable = taskConversationDirectorySnapshot.canWriteChannel
    val taskDmPeerName =
        remember(taskConversationDirectorySnapshot, taskConversationMembersSlice.members) {
            val peerHandle =
                taskConversationDirectorySnapshot.dmPeerMemberId?.let { memberId ->
                    taskConversationMembersSlice.members
                        .firstOrNull { it.id == memberId }
                        ?.handle
                        ?.trim()
                        ?.removePrefix("@")
                        ?.takeIf(String::isNotEmpty)
                }
            peerHandle ?: taskConversationDirectorySnapshot.dmFallbackTitle
        }
    // Task v2: leave the task for a place in its channel (web `onLeave` + `nav.toMessage`): its
    // source / host message, the channel itself, or a pre-v2 task's earlier discussion thread.
    fun openTaskConversationTarget(request: HomeMessageOpenRequest?, action: String) {
        val loadingPayload =
            request?.let { openRequest ->
                buildAppShellThreadPayload(
                    conversation = openRequest.conversationIdentity,
                    timeContext = renderedThread.toRaftTimeCapabilities().staticContext(),
                    alignOwnMessagesRight = renderedThread.alignOwnMessagesRight,
                    compactConsecutiveMessages = renderedThread.compactConsecutiveMessages,
                    anchorMessageId = openRequest.anchorMessageId,
                    originFallback = openRequest.originFallback,
                    onWarn = bridge::logWarn
                )
            }
        if (loadingPayload == null) {
            bridge.logWarn(
                "task_conversation_open_rejected action=$action reason=identity_unresolved " +
                    "taskId=${taskConversationTask?.id?.value.orEmpty()}"
            )
            bridge.toast(unableToOpenTaskLabel)
            return
        }
        bridge.log(
            "task_conversation_open action=$action taskId=${taskConversationTask?.id?.value.orEmpty()} " +
                "targetThreadId=${loadingPayload.sourceThreadId.orEmpty()} " +
                "focusedMessageId=${loadingPayload.focusedMessageId.orEmpty()}"
        )
        onOpenThreadPayload(loadingPayload)
    }
    fun taskConversationDirectory(task: TaskSummary): SharedConversationDirectoryState =
        listOfNotNull(
            currentServerId?.let(::ServerId)?.let { server ->
                task.channelId?.let { conversationIdentityProvider?.resolveProjection(server, it.value) }
            }
        ).toSharedConversationDirectoryState()
    val openTaskInChannel: ((TaskSummary, MessageId?, String) -> Unit) = { task, anchor, action ->
        openTaskConversationTarget(
            task.taskChannelOpenRequest(currentServerId.orEmpty(), anchor, taskConversationDirectory(task)),
            action,
        )
    }
    // Task v2 on a phone: the head is the conversation's first row; while that row is out of
    // view the top bar names the task's state and pulls the head down over the messages.
    val taskHeadScrollState = remember(taskConversationId) { TaskHeadScrollState() }
    // Back (and Escape) puts the pulled-down head back up before it leaves the page.
    RaftBackHandler(enabled = taskHeadScrollState.floatOpen, label = "task_head_float") {
        taskHeadScrollState.closeFloat()
    }
    val hasTaskHead = taskConversationTask != null && taskConversationHeaderState != null && !taskConversationHeaderState.removed
    val taskDependenciesWriteEnabled = rememberTaskDependenciesWriteEnabled(currentServerId)
    val channelBoardTasks =
        (taskConversationTasksState?.loadState as? ScreenLoadState.Content)?.data?.tasks.orEmpty()
    val channelBoardLoaded =
        taskConversationTasksState?.loadState is ScreenLoadState.Content ||
            taskConversationTasksState?.loadState is ScreenLoadState.Empty
    val taskConversationChrome: TaskConversationHeaderChrome? =
        if (hasTaskHead) {
            val headTask = taskConversationTask!!
            val headParentChannelId = (taskConversationParentChannelId ?: headTask.channelId)?.value
            val isNonDmHeadChannel =
                parseConversationKindOrNull(headTask.channelType) != ConversationKind.DirectMessage &&
                    !isAgentLoungeSlug(taskConversationDirectorySnapshot.channelName ?: headTask.channelName)
            val canonicalHeadChannel =
                if (isNonDmHeadChannel && headParentChannelId != null) {
                    rememberChannelDisplay(
                        serverId = currentServerId,
                        channelId = headParentChannelId,
                        fallbackName = taskConversationDirectorySnapshot.channelName ?: headTask.channelName.orEmpty(),
                        fallbackType = headTask.channelType,
                    )
                } else {
                    null
                }
            val effectiveChannelNameOverride =
                canonicalHeadChannel?.name?.takeIf { it.isNotBlank() && !isAgentLoungeSlug(it) }
                    ?: taskConversationDirectorySnapshot.channelName
            val effectiveIsJointChannel =
                if (canonicalHeadChannel != null && (canonicalHeadChannel.isCanonicalLoaded || canonicalHeadChannel.isJoint)) {
                    canonicalHeadChannel.isJoint
                } else {
                    null
                }
            headTask.taskConversationHeaderChrome(
                state = taskConversationHeaderState!!,
                summarized = taskHeadScrollState.collapsed,
                headFloatOpen = taskHeadScrollState.floatOpen,
                onToggleHeadFloat = { taskHeadScrollState.toggleFloat() },
                onViewInChannel = {
                    openTaskInChannel(headTask, headTask.taskViewInChannelAnchor(), "view_in_channel")
                },
                onToggleFollow = { followed -> taskConversationHeaderViewModel?.toggleFollow(followed) },
                onNoteFollowedLocally = { taskConversationHeaderViewModel?.noteFollowedLocally() },
                serverId = currentServerId,
                viewerUserId = currentSession?.user?.id,
                dmPeerName = taskDmPeerName,
                channelNameOverride = effectiveChannelNameOverride,
                isJointChannelOverride = effectiveIsJointChannel,
                onAddDependency =
                    { taskHeadScrollState.afterPickerOpen = true }.takeIf {
                        taskDependenciesWriteEnabled &&
                            taskConversationTasksViewModel != null &&
                            taskConversationTasksState?.standIn != true &&
                            taskConversationTask.canEditTaskAfter(taskConversationChannelWritable)
                    },
                // Web #14115: the creator, or a server owner / admin (`deleteAnyTask`); asks first.
                onDeleteTask =
                    { taskHeadScrollState.deleteConfirming = true }.takeIf {
                        taskConversationTasksViewModel != null &&
                            taskConversationTask.canBeDeletedBy(
                                currentSession?.user?.id,
                                currentSession?.servers?.firstOrNull { it.id == currentServerId }?.role,
                                canWriteChannel = taskConversationChannelWritable,
                            )
                    },
            )
        } else {
            null
        }
    // The page's live clock supplies "today": the static context has none, and without it the
    // head's Source and History times fell back to the raw wire timestamp (1.17.0 build 3 smoke).
    val taskConversationTimeContext =
        timeContextProvider.dateContext ?: renderedThread.toRaftTimeCapabilities().staticContext()
    val nextSnapshot =
        if (hasTaskHead) {
            ThreadTaskHeadRenderSnapshot(
                task = taskConversationTask!!,
                headerState = taskConversationHeaderState!!,
                detailsState = taskConversationDetailsState,
                statusUpdating = taskConversationTasksState?.isTaskUpdating(taskConversationTask.id.value) == true,
                membersSlice = taskConversationMembersSlice,
                timeContext = taskConversationTimeContext,
                // The offline stand-in refuses writes: its status and assignee are plain facts.
                editable = taskConversationTasksState?.standIn != true,
                canWriteChannel = taskConversationChannelWritable,
                serverId = currentServerId,
                viewerUserId = currentSession?.user?.id,
                agentStatusResolver = agentStatusResolver,
                boardTasks = channelBoardTasks,
                boardLoaded = channelBoardLoaded,
                taskDependenciesWriteEnabled = taskDependenciesWriteEnabled,
            )
        } else {
            null
        }
    val snapshotState = rememberUpdatedState(nextSnapshot)
    val keyboardUpState = rememberUpdatedState(adaptivePageKeyboardUp)
    val hasTasksViewModelState = rememberUpdatedState(taskConversationTasksViewModel != null)
    val host =
        remember(taskHeadScrollState, snapshotState, keyboardUpState, hasTasksViewModelState) {
            ThreadTaskHeadHost(
                scrollState = taskHeadScrollState,
                snapshotState = snapshotState,
                keyboardUpState = keyboardUpState,
                hasTasksViewModelState = hasTasksViewModelState,
            )
        }
    SideEffect {
        host.onUpdateStatus = { task, status ->
            taskConversationTasksViewModel?.let { TaskHeadEdits(it::dispatch).updateStatus(task, status) }
        }
        host.onMoveToBacklog = { task, reason ->
            taskConversationTasksViewModel?.let { TaskHeadEdits(it::dispatch).moveToBacklog(task, reason) }
        }
        host.onAssign = { task, member ->
            taskConversationTasksViewModel?.let { TaskHeadEdits(it::dispatch).assign(task, member) }
        }
        host.onAssignWithReason = { task, member, reason ->
            taskConversationTasksViewModel?.let { TaskHeadEdits(it::dispatch).assign(task, member, reason) }
        }
        host.onAssignWithAnswers = { task, member, reason, answers ->
            taskConversationTasksViewModel?.let { TaskHeadEdits(it::dispatch).assign(task, member, reason, answers) }
        }
        host.onOpenSource = { task ->
            openTaskInChannel(task, task.taskHeadSourceMessageId(), "source")
        }
        // The creator's face and name: their profile, as a message author's avatar opens it.
        host.onOpenCreator = { person ->
            onOpenMemberProfile(
                renderedThread,
                renderedTimelineSlice,
                MemberDetailIdentity(MemberId(person.id), person.kind, currentServerId?.takeIf { it.isNotBlank() }?.let(::ServerId)),
            )
        }
        host.onOpenEarlierDiscussion = { task, details ->
            val earlier = details.earlierDiscussion.valueOrNull
            openTaskConversationTarget(
                task.taskEarlierDiscussionOpenRequest(
                    serverId = currentServerId.orEmpty(),
                    threadChannelId = earlier?.threadChannelId,
                    conversationDirectory = taskConversationDirectory(task),
                ),
                "earlier_discussion",
            )
        }
        host.onRetryHistory = { taskConversationDetailsViewModel?.retryHistory() }
        host.onAmend = { task, patch, expectedRevision ->
            taskConversationTasksViewModel.taskHeadAmend(task)?.invoke(patch, expectedRevision)
                ?: TaskAmendResult.Failed(ScreenError(code = "task_head_no_store", retryable = false, traceId = null))
        }
        // Once deleted the page closes, as on `task:deleted` (web closes the dialog).
        host.onDelete = { task ->
            val deleteCall =
                taskConversationTasksViewModel.taskHeadDelete(task) {
                    taskConversationHeaderViewModel?.onTaskDeleted(task.id, null)
                }
            if (deleteCall == null) {
                ScreenError(code = "task_head_no_store", retryable = false, traceId = null)
            } else {
                deleteCall()
            }
        }
        host.onOpenAssigneeProfile = { person ->
            onOpenMemberProfile(
                renderedThread,
                renderedTimelineSlice,
                MemberDetailIdentity(MemberId(person.id), person.kind, currentServerId?.takeIf { it.isNotBlank() }?.let(::ServerId)),
            )
        }
        host.onUpdateAfter = { task, add, remove ->
            taskConversationTasksViewModel?.updateTaskAfter(task, add = add, remove = remove)
                ?: TaskAfterUpdateResult.Failed(ScreenError(code = "task_head_no_store", retryable = false, traceId = null))
        }
        host.onOpenDependencyTask =
            onOpenTaskSummary?.let { open ->
                { target -> open(target, "task_dependency") }
            }
        host.onRequestBoardTasks = {
            taskConversationTasksViewModel?.dispatch(SharedTasksRouteIntent.Refresh)
        }
    }
    val pageSlotContent: @Composable () -> Unit = remember(host) { { host.Render(TaskHeadPlacement.Page) } }
    val pullDownSlotContent: @Composable () -> Unit = remember(host) { { host.Render(TaskHeadPlacement.PullDown) } }
    val firstRowSlotContent: @Composable () -> Unit = remember(host) { { host.Render(TaskHeadPlacement.FirstRow) } }
    val taskConversationBar: (@Composable () -> Unit)? = pageSlotContent.takeIf { hasTaskHead }
    val taskConversationFloat: (@Composable () -> Unit)? = pullDownSlotContent.takeIf { hasTaskHead }
    val taskConversationHeadRow = rememberTaskConversationHeadRow(taskHeadScrollState, firstRowSlotContent)
    return ThreadTaskConversationHead(
        taskHeadScrollState = taskHeadScrollState,
        taskConversationChrome = taskConversationChrome,
        taskConversationBar = taskConversationBar,
        taskConversationFloat = taskConversationFloat,
        taskConversationHeadRow = taskConversationHeadRow,
        canWriteChannel = taskConversationChannelWritable,
    )
}
