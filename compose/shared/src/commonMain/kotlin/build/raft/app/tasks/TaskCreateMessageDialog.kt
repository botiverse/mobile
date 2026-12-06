package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.components.rememberRaftTextareaEditorModifier
import build.raft.app.data.DataResult
import build.raft.app.data.DefaultTaskCreateStatus
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedTasksDataSource
import build.raft.app.data.SharedTasksDataStore
import build.raft.app.data.SharedTasksQueryStore
import build.raft.app.data.TaskCreateDraft
import build.raft.app.data.TasksQueryIntent
import build.raft.app.data.canWriteTasksInChannel
import build.raft.app.data.taskChannelWriteFacts
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ServerId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftSelectTrigger
import build.raft.designsystem.components.RaftTextarea
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.launch

internal const val TaskCreateMessageDialogTestTag = "create-task-message-dialog"
internal const val TaskCreateMessageChannelTestTag = "create-task-channel"
internal const val TaskCreateMessageInputTestTag = "create-task-message"
internal const val TaskCreateMessageSubmitTestTag = "create-task-submit"
internal const val TaskCreateMessageCancelTestTag = "create-task-cancel"

private val WritableTaskCreateChannelKinds = setOf("channel", "private", "joint")

internal data class CreateTaskChannelOption(
    val id: ChannelId,
    val label: String,
    val sortKey: String,
)

/**
 * Web `taskFromMessage` (`createTaskForm.ts`): first trimmed line is the task title; any remaining
 * non-blank lines form the optional description. Blank input yields `null`.
 */
internal fun taskFromMessage(text: String): TaskCreateDraft? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    val newline = trimmed.indexOf('\n')
    if (newline < 0) return TaskCreateDraft(title = trimmed)
    val title = trimmed.substring(0, newline).trim()
    if (title.isEmpty()) return null
    val description = trimmed.substring(newline + 1).trim().takeIf { it.isNotEmpty() }
    return TaskCreateDraft(title = title, description = description)
}

/**
 * Web `useCreateTaskChannel` (`createTaskForm.ts`, slock #18141): writable non-lounge channels
 * (`channel`, `private`, `joint`) for the active server sorted alphabetically and labeled `#name`,
 * followed by held writable Agent Lounges (when [loungesEnabled]) sorted alphabetically and labeled
 * via [formatLoungeTitle].
 */
internal fun writableTaskCreateChannels(
    directory: SharedConversationDirectoryState,
    serverId: String?,
    loungesEnabled: Boolean = false,
    knownLounges: Collection<build.raft.app.data.RaftAgentLounge> = emptyList(),
    members: List<build.raft.app.model.MemberProfile> = emptyList(),
    formatLoungeTitle: (String?) -> String = ::agentLoungeTitleNow,
): List<CreateTaskChannelOption> {
    if (serverId.isNullOrBlank()) return emptyList()
    val rooms =
        directory.projectionsByCanonicalId.values
            .asSequence()
            .filter { projection ->
                projection.serverId == serverId &&
                    (projection.conversationKind == ConversationKind.Channel || projection.conversationKind == ConversationKind.Joint) &&
                    projection.channelKind.lowercase() in WritableTaskCreateChannelKinds &&
                    projection.loungeAgentId.isNullOrBlank() &&
                    canWriteTasksInChannel(projection.taskChannelWriteFacts())
            }
            .map { projection ->
                val cleanName = projection.title.trim().removePrefix("#").ifBlank { projection.canonicalChannelId }
                CreateTaskChannelOption(
                    id = ChannelId(projection.canonicalChannelId),
                    label = "#$cleanName",
                    sortKey = cleanName.lowercase(),
                )
            }
            .sortedWith(compareBy<CreateTaskChannelOption> { it.sortKey }.thenBy { it.id.value })
            .toList()
    if (!loungesEnabled) return rooms

    val membersById = members.associateBy { it.id.value }
    val seenLoungeIds = linkedSetOf<String>()
    val lounges = mutableListOf<CreateTaskChannelOption>()

    knownLounges.forEach { lounge ->
        val channelId = lounge.channelId.value.trim()
        if (channelId.isEmpty() || lounge.agentId.isBlank()) return@forEach
        // Record every known Lounge id before the writability check so the directory fallback
        // below cannot resurrect a Lounge known to be archived or read-only (`canPost = false`).
        if (!seenLoungeIds.add(channelId)) return@forEach
        if (
            !canWriteTasksInChannel(
                build.raft.app.data.TaskChannelWriteFacts(
                    lounge = true,
                    archived = lounge.archived,
                    canPost = lounge.canPost,
                )
            )
        ) {
            return@forEach
        }
        val agentDisplayName =
            membersById[lounge.agentId]?.displayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: lounge.displayAgentName
        val label = formatLoungeTitle(agentDisplayName)
        lounges +=
            CreateTaskChannelOption(
                id = ChannelId(channelId),
                label = label,
                sortKey = label.lowercase(),
            )
    }

    directory.projectionsByCanonicalId.values.forEach { projection ->
        if (projection.serverId != serverId) return@forEach
        val loungeAgentId = projection.loungeAgentId?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
        if (!canWriteTasksInChannel(projection.taskChannelWriteFacts())) return@forEach
        if (!seenLoungeIds.add(projection.canonicalChannelId)) return@forEach
        val agentDisplayName = membersById[loungeAgentId]?.displayName?.trim()?.takeIf { it.isNotEmpty() }
        val label = formatLoungeTitle(agentDisplayName)
        lounges +=
            CreateTaskChannelOption(
                id = ChannelId(projection.canonicalChannelId),
                label = label,
                sortKey = label.lowercase(),
            )
    }

    lounges.sortWith(compareBy<CreateTaskChannelOption> { it.sortKey }.thenBy { it.id.value })
    return rooms + lounges
}

@Composable
internal fun rememberWritableTaskCreateChannels(
    directory: SharedConversationDirectoryState,
    serverId: String?,
    loungesEnabled: Boolean = false,
    knownLounges: Collection<build.raft.app.data.RaftAgentLounge>? = null,
    members: List<build.raft.app.model.MemberProfile> = emptyList(),
): List<CreateTaskChannelOption> {
    val loungesByServer by build.raft.app.data.RaftAgentLounges.lounges.collectAsState()
    val defaultKnownLounges =
        remember(loungesByServer, serverId, loungesEnabled) {
            if (!loungesEnabled || serverId.isNullOrBlank()) emptyList()
            else loungesByServer[serverId]?.values?.toList().orEmpty()
        }
    val effectiveKnownLounges = knownLounges ?: defaultKnownLounges
    return remember(directory, serverId, loungesEnabled, effectiveKnownLounges, members) {
        writableTaskCreateChannels(
            directory = directory,
            serverId = serverId,
            loungesEnabled = loungesEnabled,
            knownLounges = effectiveKnownLounges,
            members = members,
        )
    }
}

/** Localized refusal strings for [TaskCreateMessageFlow] (web `createTaskForm.ts`). */
internal data class TaskCreateMessageErrorStrings(
    val joinFirst: String,
    val readOnly: String,
    val archived: String,
    val accessChanged: String,
    val messageTooLong: String,
    val fallback: String,
)

@Composable
internal fun rememberTaskCreateMessageErrorStrings(): TaskCreateMessageErrorStrings =
    TaskCreateMessageErrorStrings(
        joinFirst = stringResource(Res.string.tasks_create_error_join_first),
        readOnly = stringResource(Res.string.tasks_create_error_read_only),
        archived = stringResource(Res.string.tasks_create_error_archived),
        accessChanged = stringResource(Res.string.tasks_create_error_access_changed),
        messageTooLong = stringResource(Res.string.tasks_create_error_message_too_long),
        fallback = stringResource(Res.string.tasks_create_failed),
    )

/** Maps server refusal codes from `POST /tasks/channel/:channelId` to localized copy. */
internal fun resolveTaskCreateMessageError(
    serverCode: String?,
    serverMessage: String?,
    strings: TaskCreateMessageErrorStrings,
): String =
    when (serverCode?.trim()?.lowercase()) {
        "channel_membership_required", "membership_required" -> strings.joinFirst
        "channel_read_only", "quota_read_only" -> strings.readOnly
        "channel_archived" -> strings.archived
        "channel_access_changed" -> strings.accessChanged
        "task_source_message_too_long" -> strings.messageTooLong
        else -> serverMessage?.takeIf { it.isNotBlank() } ?: strings.fallback
    }

internal sealed interface TaskCreateMessageOutcome {
    data class Created(val tasks: List<TaskSummary>) : TaskCreateMessageOutcome

    data class Failed(
        val message: String,
        val serverCode: String? = null,
        val blocker: PermissionBlocker? = null,
    ) : TaskCreateMessageOutcome
}

@OptIn(ExperimentalUuidApi::class)
private fun newTaskCreateSourceRandomId(): String = Uuid.random().toString()

/**
 * Posts one task from the global Tasks page (`POST /tasks/channel/:channelId` with
 * `sourceRandomId`), retrying once with a fresh UUID if the server responds `source_random_id_reused`.
 */
internal suspend fun submitCreateTaskMessage(
    serverId: String,
    channelId: ChannelId,
    draft: TaskCreateDraft,
    status: TaskStatus,
    sourceRandomId: String,
    tasksDataSource: SharedTasksDataSource,
    tasksDataStore: SharedTasksDataStore?,
    errorStrings: TaskCreateMessageErrorStrings,
    mintSourceRandomId: () -> String = ::newTaskCreateSourceRandomId,
    onSourceRandomIdMinted: (String) -> Unit = {},
): TaskCreateMessageOutcome {
    suspend fun attempt(randomId: String): DataResult<build.raft.app.data.TaskSnapshot> =
        tasksDataSource.createTaskFromMessageText(
            serverId = ServerId(serverId),
            channelId = channelId,
            draft = draft,
            status = status,
            sourceRandomId = randomId,
        )

    var result = attempt(sourceRandomId)
    val reused =
        (result as? DataResult.Error)?.error?.serverCode?.equals("source_random_id_reused", ignoreCase = true) == true
    if (reused) {
        val fresh = mintSourceRandomId()
        onSourceRandomIdMinted(fresh)
        result = attempt(fresh)
    }

    return when (result) {
        is DataResult.Content -> {
            result.data.tasks.forEach { task -> tasksDataStore?.upsertTaskForCurrentOwner(serverId, task) }
            TaskCreateMessageOutcome.Created(result.data.tasks)
        }
        is DataResult.Error ->
            TaskCreateMessageOutcome.Failed(
                message = resolveTaskCreateMessageError(result.error.serverCode, result.error.serverMessage, errorStrings),
                serverCode = result.error.serverCode,
            )
        is DataResult.NoPermission ->
            TaskCreateMessageOutcome.Failed(
                message = resolveTaskCreateMessageError(result.blocker.serverCode, result.blocker.serverMessage, errorStrings),
                serverCode = result.blocker.serverCode,
                blocker = result.blocker,
            )
        is DataResult.Empty ->
            TaskCreateMessageOutcome.Failed(message = errorStrings.fallback)
    }
}

private data class TaskCreateSourceKey(
    val channelId: ChannelId,
    val draft: TaskCreateDraft,
    val randomId: String,
)

/**
 * State holder for the global Tasks page "New task" dialog (web `CreateTaskMessageDialog`).
 * Keeps one idempotent `sourceRandomId` per `(channelId, draft)` across retries so a retry after a
 * transient error does not post a duplicate source message.
 */
internal class TaskCreateMessageFlow(
    private val mintSourceRandomId: () -> String = ::newTaskCreateSourceRandomId,
) {
    var isOpen by mutableStateOf(false)
        private set
    var defaultChannelId by mutableStateOf<ChannelId?>(null)
        private set
    var submitting by mutableStateOf(false)
        private set
    var errorText by mutableStateOf<String?>(null)
        private set
    var sessionToken by mutableStateOf(0)
        private set

    private var sourceKey: TaskCreateSourceKey? = null

    fun open(defaultChannelId: ChannelId? = null) {
        if (submitting) return
        this.defaultChannelId = defaultChannelId
        this.errorText = null
        this.sourceKey = null
        this.sessionToken += 1
        this.isOpen = true
    }

    fun dismiss(): Boolean {
        if (submitting) return false
        isOpen = false
        errorText = null
        sourceKey = null
        return true
    }

    suspend fun submit(
        channelId: ChannelId,
        draft: TaskCreateDraft,
        status: TaskStatus,
        serverId: String,
        tasksDataSource: SharedTasksDataSource,
        tasksDataStore: SharedTasksDataStore?,
        errorStrings: TaskCreateMessageErrorStrings,
    ): TaskCreateMessageOutcome? {
        if (!isOpen || submitting) return null
        submitting = true
        errorText = null
        val key =
            sourceKey?.takeIf { it.channelId == channelId && it.draft == draft }
                ?: TaskCreateSourceKey(channelId, draft, mintSourceRandomId()).also { sourceKey = it }
        try {
            val outcome =
                submitCreateTaskMessage(
                    serverId = serverId,
                    channelId = channelId,
                    draft = draft,
                    status = status,
                    sourceRandomId = key.randomId,
                    tasksDataSource = tasksDataSource,
                    tasksDataStore = tasksDataStore,
                    errorStrings = errorStrings,
                    mintSourceRandomId = mintSourceRandomId,
                    onSourceRandomIdMinted = { fresh ->
                        sourceKey = TaskCreateSourceKey(channelId, draft, fresh)
                    },
                )
            when (outcome) {
                is TaskCreateMessageOutcome.Created -> {
                    isOpen = false
                    sourceKey = null
                }
                is TaskCreateMessageOutcome.Failed -> {
                    errorText = outcome.message
                }
            }
            return outcome
        } finally {
            submitting = false
        }
    }
}

/**
 * Global Tasks page "New task" dialog (web `CreateTaskMessageDialog`, slock):
 * picks a writable channel, composes one message (line 1 = title, rest = description), and chooses
 * initial status (`Backlog`, `Todo`, `In progress`; defaults to `Todo`).
 */
@Composable
internal fun TaskCreateMessageDialog(
    channels: List<CreateTaskChannelOption>,
    defaultChannelId: ChannelId?,
    submitting: Boolean,
    errorText: String?,
    onDismiss: () -> Unit,
    onSubmit: (channelId: ChannelId, draft: TaskCreateDraft, status: TaskStatus) -> Unit,
    sessionKey: Any = Unit,
) {
    val initialChannelId =
        remember(sessionKey, defaultChannelId, channels) {
            defaultChannelId?.takeIf { candidate -> channels.any { it.id == candidate } }
        }
    var selectedChannelId by remember(sessionKey) { mutableStateOf(initialChannelId) }
    var userPickedChannel by remember(sessionKey) { mutableStateOf(false) }
    LaunchedEffect(sessionKey, initialChannelId) {
        if (!userPickedChannel && selectedChannelId == null && initialChannelId != null) {
            selectedChannelId = initialChannelId
        }
    }
    var channelErrorVisible by remember(sessionKey) { mutableStateOf(false) }
    var channelMenuExpanded by remember(sessionKey) { mutableStateOf(false) }
    var channelTriggerWidth by remember { mutableStateOf(0) }
    var messageText by remember(sessionKey) { mutableStateOf("") }
    var status by remember(sessionKey) { mutableStateOf(DefaultTaskCreateStatus) }
    val density = LocalDensity.current
    val selectedChannel = channels.firstOrNull { it.id == selectedChannelId }
    val draft = taskFromMessage(messageText)
    val commitLabel =
        stringResource(if (submitting) Res.string.tasks_create_sending else Res.string.tasks_create_send_and_create)
    val commitEnabled = !submitting && draft != null
    val attemptSubmit = {
        val currentDraft = taskFromMessage(messageText)
        if (!submitting && currentDraft != null) {
            val targetChannelId = selectedChannel?.id
            if (targetChannelId == null) {
                channelErrorVisible = true
            } else {
                channelErrorVisible = false
                onSubmit(targetChannelId, currentDraft, status)
            }
        }
    }
    RaftUnifiedDialog(
        title = stringResource(Res.string.tasks_create_title_one),
        onDismiss = { if (!submitting) onDismiss() },
        dismissEnabled = !submitting,
        dismissOnOutsideTap = false,
        keyboardAvoidanceEnabled = true,
        contentPadding = RaftAppSpacing.Md,
        contentSpacing = RaftAppSpacing.Md,
        presentation = RaftDialogPresentation.Sheet,
        commitLabel = commitLabel,
        onCommit = attemptSubmit,
        commitEnabled = commitEnabled,
        commitLoading = submitting,
        modifier = Modifier.testTag(TaskCreateMessageDialogTestTag),
    ) {
        // Composed inside RaftUnifiedDialog so it registers with the Modal's focus-dismiss host
        // and the dialog's LocalRaftDialogKeyboardHeightChange (important on tablet centered mode).
        val messageInputModifier = rememberRaftTextareaEditorModifier(autoFocus = true)
        Column(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Md),
        ) {
            errorText?.let { RaftBanner(description = it, status = RaftBannerStatus.Warning) }
            RaftField(
                label = stringResource(Res.string.tasks_create_post_in),
                error = if (channelErrorVisible) stringResource(Res.string.tasks_create_channel_required) else null,
                enabled = !submitting,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box {
                    RaftSelectTrigger(
                        value = selectedChannel?.label,
                        placeholder = stringResource(Res.string.tasks_create_channel_placeholder),
                        onClick = { if (!submitting && channels.isNotEmpty()) channelMenuExpanded = true },
                        modifier = Modifier.onSizeChanged { channelTriggerWidth = it.width }.testTag(TaskCreateMessageChannelTestTag),
                        enabled = !submitting && channels.isNotEmpty(),
                        invalid = channelErrorVisible,
                        expanded = channelMenuExpanded,
                        onCollapse = { channelMenuExpanded = false },
                    )
                    RaftDropdownMenu(
                        expanded = channelMenuExpanded,
                        onDismissRequest = { channelMenuExpanded = false },
                        minWidth = maxOf(220.dp, with(density) { channelTriggerWidth.toDp() }),
                        offset = 4.dp,
                    ) {
                        channels.forEach { option ->
                            RaftMenuItem(
                                text = option.label,
                                checked = option.id == selectedChannelId,
                                onClick = {
                                    channelMenuExpanded = false
                                    userPickedChannel = true
                                    selectedChannelId = option.id
                                    channelErrorVisible = false
                                },
                                modifier = Modifier.testTag("$TaskCreateMessageChannelTestTag-${option.id.value}"),
                            )
                        }
                    }
                }
            }
            RaftTextarea(
                value = messageText,
                onValueChange = { messageText = it },
                modifier = Modifier.fillMaxWidth(),
                inputModifier = messageInputModifier.testTag(TaskCreateMessageInputTestTag),
                placeholder = stringResource(Res.string.tasks_create_message_placeholder),
                enabled = !submitting,
                minHeight = 96.dp,
            )
            TaskCreateStatusField(
                value = status,
                onValueChange = { status = it },
                titleCount = 1,
                enabled = !submitting,
            )
        }
        RaftDialogFooter {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = { if (!submitting) onDismiss() },
                enabled = !submitting,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                modifier = Modifier.testTag(TaskCreateMessageCancelTestTag),
            )
            RaftButton(
                text = commitLabel,
                onClick = attemptSubmit,
                enabled = commitEnabled,
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
                modifier = Modifier.testTag(TaskCreateMessageSubmitTestTag),
            )
        }
    }
}

/**
 * Mounts [TaskCreateMessageDialog] for the global Tasks tab without adding bytecode weight to
 * `SettingsHomePage.kt`.
 */
@Composable
internal fun TaskCreateMessageDialogHost(
    flow: TaskCreateMessageFlow,
    channels: List<CreateTaskChannelOption>,
    serverId: String?,
    tasksDataSource: SharedTasksDataSource,
    tasksDataStore: SharedTasksDataStore?,
    tasksQueryStore: SharedTasksQueryStore?,
    onOpenTask: (TaskSummary) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val latestServerId by rememberUpdatedState(serverId)
    val latestOnOpenTask by rememberUpdatedState(onOpenTask)
    if (!flow.isOpen) return
    val errorStrings = rememberTaskCreateMessageErrorStrings()
    TaskCreateMessageDialog(
        channels = channels,
        defaultChannelId = flow.defaultChannelId,
        submitting = flow.submitting,
        errorText = flow.errorText,
        onDismiss = { flow.dismiss() },
        onSubmit = { channelId, draft, status ->
            val currentServerId = serverId?.takeIf { it.isNotBlank() } ?: return@TaskCreateMessageDialog
            scope.launch {
                val outcome =
                    flow.submit(
                        channelId = channelId,
                        draft = draft,
                        status = status,
                        serverId = currentServerId,
                        tasksDataSource = tasksDataSource,
                        tasksDataStore = tasksDataStore,
                        errorStrings = errorStrings,
                    )
                if (outcome is TaskCreateMessageOutcome.Created && latestServerId == currentServerId) {
                    tasksQueryStore?.dispatch(TasksQueryIntent.Refresh)
                    outcome.tasks.singleOrNull()?.let { latestOnOpenTask(it) }
                }
            }
        },
        sessionKey = flow.sessionToken,
    )
}
