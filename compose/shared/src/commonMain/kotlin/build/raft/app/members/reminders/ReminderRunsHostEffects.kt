package build.raft.app.members.reminders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import build.raft.app.base.BridgeModule
import build.raft.app.compat.pager.Pager
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentReminderRunTask
import build.raft.app.data.AgentReminderRunsPage
import build.raft.app.data.AgentReminderSnapshot
import build.raft.app.data.AgentRemindersLoadState
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedAgentDetailIntent
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeStore
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.defaultNowMillis
import build.raft.app.members.MemberDetailRouteProvider
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.settings.buildStandaloneConversationThreadLaunchPayload
import build.raft.app.shell.openRaftPage
import build.raft.app.shell.withRaftConversationServer
import build.raft.app.taskConversationLaunchIdentity
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.toThreadPageData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val QUARTER_HOUR_TICK_MS: Long = 15L * 60_000L

/**
 * Bundled reminder-runs host inputs passed into [build.raft.app.members.MembersAgentRemindersTab]
 * and [build.raft.app.members.profilev2.AgentProfileV2Inputs] so composable parameter counts stay
 * well below the 31-parameter ART boundary.
 */
internal class MembersAgentRemindersRunsInputs(
    val enabled: Boolean,
    val agentName: String,
    val nowEpochMillis: Long,
    val onRetryList: (() -> Unit)? = null,
    val onOpenReminder: ((String) -> Unit)? = null,
    val loadRuns: (suspend (reminderId: String, before: String?, limit: Int) -> DataResult<AgentReminderRunsPage>)? = null,
    val resolveDmPeerName: ((channelId: String) -> String?)? = null,
    val onOpenTask: ((AgentReminderRunTask) -> Unit)? = null,
) {
    fun withOnOpenReminder(handler: ((String) -> Unit)?): MembersAgentRemindersRunsInputs =
        MembersAgentRemindersRunsInputs(
            enabled = enabled,
            agentName = agentName,
            nowEpochMillis = nowEpochMillis,
            onRetryList = onRetryList,
            onOpenReminder = handler,
            loadRuns = loadRuns,
            resolveDmPeerName = resolveDmPeerName,
            onOpenTask = onOpenTask,
        )
}

/**
 * Resolves a DM peer's handle/display name for a DM task whose `ref` the server omitted
 * (`ReminderRunTasks.tsx` `useDmPeerNameLookup`).
 */
internal fun resolveMemberDetailDmPeerName(
    channelId: String,
    serverId: ServerId,
    sharedHomeStore: SharedHomeStore?,
    serverMembersState: SharedServerMembersState,
): String? {
    val cleanId = channelId.trim().takeIf { it.isNotEmpty() } ?: return null
    val homeContent = sharedHomeStore?.state?.value?.content as? SharedHomeContentState.Content
    val dmRow =
        homeContent
            ?.baseSnapshot
            ?.directMessages
            ?.firstOrNull { it.channelId.value == cleanId || it.threadId.value == cleanId }
    val memberId = dmRow?.presenceMemberId
    if (memberId != null) {
        val member =
            serverMembersState
                .entryFor(serverId)
                ?.membersById
                ?.get(memberId.value.trim())
        member?.handle?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }?.let { return it }
        member?.displayName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    return dmRow?.name?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
}

/**
 * Opens a task created by a reminder run (`ReminderRunTasks.tsx` `TaskLink.open`):
 * direct task conversation when `conversationChannelId` is present on a non-legacy, non-joint
 * task; otherwise resolves via `POST /tasks/:id/conversation`.
 */
internal suspend fun openMemberDetailReminderRunTask(
    task: AgentReminderRunTask,
    serverId: ServerId,
    provider: MemberDetailRouteProvider,
    pager: Pager,
    bridge: BridgeModule,
    timeContext: RaftTimeContext,
    openFailedToast: String,
) = openMemberDetailReminderRunTask(
    task = task,
    serverId = serverId,
    tasksDataSource = provider.tasksDataSource,
    storeScope = provider.storeScope,
    pager = pager,
    bridge = bridge,
    timeContext = timeContext,
    openFailedToast = openFailedToast,
)

internal suspend fun openMemberDetailReminderRunTask(
    task: AgentReminderRunTask,
    serverId: ServerId,
    tasksDataSource: build.raft.app.data.SharedTasksDataSource?,
    storeScope: build.raft.app.data.RaftShellStoreScope,
    pager: Pager,
    bridge: BridgeModule,
    timeContext: RaftTimeContext,
    openFailedToast: String,
) {
    val directConversationId =
        task.conversationChannelId
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !task.legacy && task.channelType != "joint" }
            ?.let(::ChannelId)
    val resolvedConversationId: ChannelId? =
        if (directConversationId != null) {
            directConversationId
        } else {
            if (tasksDataSource == null) {
                bridge.toast(openFailedToast)
                return
            }
            when (val opened = tasksDataSource.openTaskConversation(serverId, TaskId(task.id))) {
                is DataResult.Content -> opened.data.conversationChannelId
                is DataResult.Error -> {
                    bridge.errorToast(opened.error.serverMessage?.takeIf { it.isNotBlank() } ?: openFailedToast, opened.error)
                    return
                }
                is DataResult.NoPermission -> {
                    bridge.errorToast(opened.blocker.serverMessage?.takeIf { it.isNotBlank() } ?: openFailedToast, opened.blocker)
                    return
                }
                is DataResult.Empty -> {
                    bridge.toast(openFailedToast)
                    return
                }
            }
        }
    if (resolvedConversationId == null) {
        bridge.toast(openFailedToast)
        return
    }
    val launchPayload =
        buildStandaloneConversationThreadLaunchPayload(
            conversation = taskConversationLaunchIdentity(resolvedConversationId),
            timeContext = timeContext,
            instanceIdOverride = "reminder-run-task-${task.id}",
        )
    if (launchPayload == null) {
        bridge.toast(openFailedToast)
        return
    }
    pager.openRaftPage(
        pageName = THREAD_PAGE,
        pageData = launchPayload.toThreadPageData().withRaftConversationServer(serverId.value),
        storeScopeOverride = storeScope,
        onMissingScope = { bridge.toast(openFailedToast) },
    )
}

/**
 * Coordinates reminder-runs list reads, realtime `reminder:*` quiet reloads, reconnect/resume
 * refreshes, and 15-minute relative boundary ticks for an open agent detail page.
 *
 * When [reminderRunsEnabled] is OFF and the agent never loaded fired reminders, makes zero
 * extra HTTP requests.
 */
@Composable
internal fun rememberMemberDetailReminderRunsInputs(
    provider: MemberDetailRouteProvider,
    pager: Pager,
    bridge: BridgeModule,
    serverId: ServerId,
    agentId: MemberId,
    agentName: String,
    detail: AgentDetailSnapshot?,
    canViewPrivate: Boolean,
    deleted: Boolean,
    appManaged: Boolean,
    bounded: Boolean,
    reminderRunsEnabled: Boolean,
    pageVisible: Boolean,
    pageVisibleTick: Int,
    detailRefreshKey: Int = 0,
    timeContext: RaftTimeContext,
    serverMembersState: SharedServerMembersState,
    openTaskFailedToast: String,
): MembersAgentRemindersRunsInputs {
    val scope = rememberCoroutineScope()
    var retryNonce by remember(serverId.value, agentId.value) { mutableIntStateOf(0) }
    var nowEpochMillis by remember(timeContext.nowEpochMillis) {
        mutableLongStateOf(timeContext.nowEpochMillis ?: defaultNowMillis())
    }
    val canReadReminders = canViewPrivate && !deleted && !appManaged && !bounded

    // Quarter-hour tick while visible & enabled so "today" / 24h missed boundaries stay current.
    LaunchedEffect(reminderRunsEnabled, pageVisible, pageVisibleTick, timeContext.nowEpochMillis) {
        nowEpochMillis = timeContext.nowEpochMillis ?: defaultNowMillis()
        if (!reminderRunsEnabled || !pageVisible || timeContext.nowEpochMillis != null) return@LaunchedEffect
        while (true) {
            delay(QUARTER_HOUR_TICK_MS)
            nowEpochMillis = defaultNowMillis()
        }
    }

    suspend fun reloadReminders(includeFired: Boolean, quiet: Boolean, clearExisting: Boolean = false) {
        if (!canReadReminders) return
        if (!quiet) {
            provider.agentDetailStore.dispatch(
                SharedAgentDetailIntent.SetAgentRemindersLoading(agentId = agentId, clearExisting = clearExisting)
            )
        }
        val result =
            try {
                provider.memberRepository.getAgentReminders(
                    priority = if (quiet) DataRequestPriority.Background else DataRequestPriority.Visible,
                    agentId = agentId,
                    includeFired = includeFired,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                DataResult.Error(ScreenError(code = "agent_reminders_load_failed", retryable = true))
            }
        when (result) {
            is DataResult.Content -> {
                provider.agentDetailStore.dispatch(
                    SharedAgentDetailIntent.SetAgentReminders(agentId = agentId, snapshot = result.data)
                )
            }
            is DataResult.Error -> {
                if (!quiet) {
                    provider.agentDetailStore.dispatch(
                        SharedAgentDetailIntent.SetAgentRemindersError(agentId = agentId, error = result.error)
                    )
                }
            }
            is DataResult.NoPermission -> {
                if (!quiet) {
                    provider.agentDetailStore.dispatch(
                        SharedAgentDetailIntent.SetAgentReminders(
                            agentId = agentId,
                            snapshot =
                                AgentReminderSnapshot(
                                    agentId = agentId,
                                    reminders = emptyList(),
                                    includesFired = includeFired,
                                    loadState = AgentRemindersLoadState.Loaded,
                                ),
                        )
                    )
                }
            }
            is DataResult.Empty -> {
                if (!quiet) {
                    provider.agentDetailStore.dispatch(
                        SharedAgentDetailIntent.SetAgentReminders(
                            agentId = agentId,
                            snapshot =
                                AgentReminderSnapshot(
                                    agentId = agentId,
                                    reminders = emptyList(),
                                    includesFired = includeFired,
                                    loadState = AgentRemindersLoadState.Loaded,
                                ),
                        )
                    )
                }
            }
        }
    }

    // Initial / flag-toggle / manual retry load.
    val detailLoaded = detail != null && !detail.fromSeed
    LaunchedEffect(serverId.value, agentId.value, canReadReminders, reminderRunsEnabled, detailLoaded, retryNonce) {
        if (!canReadReminders || !detailLoaded) return@LaunchedEffect
        val existing = detail?.remindersSnapshot
        if (reminderRunsEnabled) {
            val missingFullList = existing == null || !existing.includesFired
            val needsFreshRunsRead =
                missingFullList || existing?.loadState == AgentRemindersLoadState.Error || retryNonce > 0
            if (needsFreshRunsRead) {
                // Clear legacy scheduled-only rows before loading the full status=scheduled,fired list
                // so a partial list never flashes and a failed load doesn't leave stale rows behind.
                reloadReminders(includeFired = true, quiet = false, clearExisting = missingFullList)
            }
        } else if (existing?.includesFired == true) {
            // Flag flipped OFF while open: clear fired one-time rows and re-read scheduled only.
            reloadReminders(includeFired = false, quiet = false, clearExisting = true)
        }
    }

    // Re-fetch status=scheduled,fired when the host page triggers a full profile reload (e.g. lifecycle action).
    var lastObservedDetailRefreshKey by remember(serverId.value, agentId.value) { mutableIntStateOf(detailRefreshKey) }
    LaunchedEffect(serverId.value, agentId.value, detailRefreshKey, canReadReminders, reminderRunsEnabled, detailLoaded) {
        if (detailRefreshKey != lastObservedDetailRefreshKey) {
            lastObservedDetailRefreshKey = detailRefreshKey
            if (canReadReminders && reminderRunsEnabled && detailLoaded) {
                reloadReminders(includeFired = true, quiet = true)
            }
        }
    }

    // Quiet refresh on realtime reminder:fired / reminder:scheduled / reminder:canceled events.
    LaunchedEffect(provider.agentRemindersChangedSignals, serverId.value, agentId.value, canReadReminders, reminderRunsEnabled) {
        val signals = provider.agentRemindersChangedSignals ?: return@LaunchedEffect
        if (!canReadReminders || !reminderRunsEnabled) return@LaunchedEffect
        signals.events.collect { signal ->
            if (signal.serverId == serverId.value && (signal.ownerAgentId == null || signal.ownerAgentId == agentId)) {
                reloadReminders(includeFired = true, quiet = true)
            }
        }
    }

    // Quiet refresh when returning to the page while reminder_runs_v0 is ON.
    var lastObservedVisibleTick by remember(serverId.value, agentId.value) { mutableIntStateOf(pageVisibleTick) }
    LaunchedEffect(serverId.value, agentId.value, pageVisibleTick, canReadReminders, reminderRunsEnabled) {
        if (pageVisibleTick != lastObservedVisibleTick) {
            lastObservedVisibleTick = pageVisibleTick
            if (canReadReminders && reminderRunsEnabled) {
                reloadReminders(includeFired = true, quiet = true)
            }
        }
    }

    val loadRuns: suspend (String, String?, Int) -> DataResult<AgentReminderRunsPage> =
        remember(provider.memberRepository) {
            { targetReminderId, before, limit ->
                provider.memberRepository.getReminderRuns(
                    priority = DataRequestPriority.Visible,
                    reminderId = targetReminderId,
                    before = before,
                    limit = limit,
                )
            }
        }

    return remember(
        reminderRunsEnabled,
        agentName,
        nowEpochMillis,
        serverId,
        agentId,
        provider,
        pager,
        bridge,
        timeContext,
        serverMembersState,
        openTaskFailedToast,
        loadRuns,
    ) {
        MembersAgentRemindersRunsInputs(
            enabled = reminderRunsEnabled,
            agentName = agentName,
            nowEpochMillis = nowEpochMillis,
            onRetryList = { retryNonce += 1 },
            loadRuns = loadRuns,
            resolveDmPeerName = { channelId ->
                resolveMemberDetailDmPeerName(
                    channelId = channelId,
                    serverId = serverId,
                    sharedHomeStore = provider.sharedHomeStore,
                    serverMembersState = serverMembersState,
                )
            },
            onOpenTask = { task ->
                scope.launch {
                    openMemberDetailReminderRunTask(
                        task = task,
                        serverId = serverId,
                        provider = provider,
                        pager = pager,
                        bridge = bridge,
                        timeContext = timeContext,
                        openFailedToast = openTaskFailedToast,
                    )
                }
            },
        )
    }
}
