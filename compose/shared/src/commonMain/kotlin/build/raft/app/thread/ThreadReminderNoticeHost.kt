package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import build.raft.app.MemberDetailIdentity
import build.raft.app.base.BridgeModule
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.Pager
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.SystemNoticeSubject
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.members.MemberDetailInitialReminderIdKey
import build.raft.app.members.MembersAgentDetailTab
import build.raft.app.members.profilev2.rememberAgentProfileV2Flag
import build.raft.app.members.reminders.agentProfileAccessOf
import build.raft.app.members.reminders.canOpenAgentReminders
import build.raft.app.members.reminders.canReadAgentActivity
import build.raft.app.members.reminders.rememberReminderForbidden
import build.raft.app.members.reminders.rememberReminderRunsFlag
import build.raft.app.members.serverOrderKey
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.serverPermissionsForRole
import build.raft.app.shell.openRaftPage
import build.raft.app.shell.withRaftConversationServer

/**
 * Thread-scoped host for clickable reminder system notices (`reminder_runs_v0`,
 * botiverse/slock `#19465` `SystemNoticeReminderLink.tsx`).
 */
internal class ThreadReminderNoticeHost(
    val reminderRunsEnabled: Boolean,
    val currentUserId: String?,
    val currentServerId: String?,
    val canEditAgents: Boolean,
    val findAgent: (agentId: String) -> MemberProfile?,
    val onOpenReminder: (ownerAgentId: String, reminderId: String) -> Unit,
    val readOnlyProjection: Boolean = false,
    val onOpenAgentActivity: (agentId: String) -> Unit = {},
)

internal val LocalThreadReminderNoticeHost = compositionLocalOf<ThreadReminderNoticeHost?> { null }

@Composable
internal fun rememberThreadReminderNoticeHost(
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    bridge: BridgeModule,
    currentSession: StoredAuthSession?,
    currentServerId: String?,
    headerProjectionServerId: ServerId?,
    renderedThread: RaftThreadScreenPayload,
    threadServerMembersEntry: SharedServerMembersEntry,
): ThreadReminderNoticeHost {
    val pager = LocalActivity.current.getPager() as Pager
    val cleanProjectionServerId = headerProjectionServerId?.value?.trim()?.takeIf { it.isNotEmpty() }
    val cleanCurrentServerId = currentServerId?.trim()?.takeIf { it.isNotEmpty() }
    val readOnlyProjection =
        cleanProjectionServerId != null &&
            cleanCurrentServerId != null &&
            cleanProjectionServerId != cleanCurrentServerId
    val effectiveServerId = cleanProjectionServerId ?: cleanCurrentServerId
    val environmentId = sharedStores.apiEnvironmentStore.current().apiBaseUrl
    val currentUserId = currentSession?.user?.id
    val reminderRunsEnabled =
        rememberReminderRunsFlag(
            serverFeatureFlags = sharedStores.serverFeatureFlags,
            environmentId = environmentId,
            accountId = currentUserId.orEmpty(),
            serverId = effectiveServerId,
        )
    val agentProfileV2Enabled =
        rememberAgentProfileV2Flag(
            serverFeatureFlags = sharedStores.serverFeatureFlags,
            environmentId = environmentId,
            accountId = currentUserId.orEmpty(),
            serverId = effectiveServerId,
        )
    val canEditAgents =
        remember(currentSession?.servers, threadServerMembersEntry.server, effectiveServerId) {
            if (effectiveServerId == null) {
                false
            } else {
                val sessionRole =
                    currentSession
                        ?.servers
                        ?.firstOrNull { it.id.trim() == effectiveServerId }
                        ?.role
                serverPermissionsForRole(sessionRole).canManageSettings ||
                    (threadServerMembersEntry.server?.id?.value == effectiveServerId &&
                        threadServerMembersEntry.server?.permissions?.canManageSettings == true)
            }
        }
    return remember(
        reminderRunsEnabled,
        agentProfileV2Enabled,
        currentUserId,
        effectiveServerId,
        readOnlyProjection,
        canEditAgents,
        threadServerMembersEntry,
        renderedThread,
        pager,
        storeScope,
        bridge,
    ) {
        ThreadReminderNoticeHost(
            reminderRunsEnabled = reminderRunsEnabled,
            currentUserId = currentUserId,
            currentServerId = effectiveServerId,
            canEditAgents = canEditAgents,
            readOnlyProjection = readOnlyProjection,
            findAgent = { agentId ->
                val clean = agentId.trim()
                if (clean.isEmpty()) {
                    null
                } else {
                    threadServerMembersEntry.membersById[clean]?.takeIf { it.kind == MemberKind.Agent }
                        ?: threadServerMembersEntry.members.firstOrNull { it.kind == MemberKind.Agent && it.id.value == clean }
                }
            },
            onOpenReminder = { ownerAgentId, reminderId ->
                val identity =
                    MemberDetailIdentity(
                        memberId = MemberId(ownerAgentId),
                        kind = MemberKind.Agent,
                        sourceServerId = effectiveServerId?.let(::ServerId),
                    )
                val pageData = renderedThread.toThreadMemberDetailPageData(identity)
                if (pageData != null) {
                    pageData.put("initialAgentTab", MembersAgentDetailTab.Reminders.serverOrderKey)
                    if (agentProfileV2Enabled) {
                        pageData.put(MemberDetailInitialReminderIdKey, reminderId)
                    }
                    pager.openRaftPage(
                        pageName = MEMBER_DETAIL_PAGE,
                        pageData =
                            pageData.withRaftConversationServer(
                                effectiveServerId ?: storeScope.conversationServerId ?: storeScope.initialServerId
                            ),
                        storeScopeOverride = storeScope,
                        onMissingScope = {
                            bridge.logWarn("thread_reminder_notice_open_skip reason=missing_shell_scope agentId=$ownerAgentId")
                        },
                    )
                }
            },
            onOpenAgentActivity = { agentId ->
                val identity =
                    MemberDetailIdentity(
                        memberId = MemberId(agentId),
                        kind = MemberKind.Agent,
                        sourceServerId = effectiveServerId?.let(::ServerId),
                    )
                val pageData = renderedThread.toThreadMemberDetailPageData(identity)
                if (pageData != null) {
                    pageData.put("initialAgentTab", MembersAgentDetailTab.Activity.serverOrderKey)
                    pager.openRaftPage(
                        pageName = MEMBER_DETAIL_PAGE,
                        pageData =
                            pageData.withRaftConversationServer(
                                effectiveServerId ?: storeScope.conversationServerId ?: storeScope.initialServerId
                            ),
                        storeScopeOverride = storeScope,
                        onMissingScope = {
                            bridge.logWarn("thread_turn_refused_logs_open_skip reason=missing_shell_scope agentId=$agentId")
                        },
                    )
                }
            },
        )
    }
}

/**
 * Evaluates whether a conversation reminder notice may open the agent's reminder page.
 * Call ONLY when a system message carries a [SystemNoticeSubject.Reminder] so non-reminder lines
 * mount zero extra state observers.
 */
@Composable
internal fun rememberReminderNoticeLinkAction(
    subject: SystemNoticeSubject.Reminder,
): (() -> Unit)? {
    val host = LocalThreadReminderNoticeHost.current ?: return null
    val forbidden = rememberReminderForbidden(subject.reminderId)
    if (!host.reminderRunsEnabled || forbidden) return null
    val agent = host.findAgent(subject.ownerAgentId) ?: return null
    val access =
        agentProfileAccessOf(
            agent = agent,
            currentUserId = host.currentUserId,
            currentServerId = host.currentServerId,
            editAgents = host.canEditAgents,
        )
    if (!canOpenAgentReminders(access)) return null
    return remember(host, subject) {
        { host.onOpenReminder(subject.ownerAgentId, subject.reminderId) }
    }
}

/**
 * Evaluates whether a viewer may see the manager-only `turnId · View logs` suffix on a
 * `systemSubtype: "agent.turn_refused"` notice (`botiverse/slock#20323` `SystemNoticeTurnRefusedSuffix.tsx`).
 * Call ONLY when a system message carries a [SystemNoticeSubject.AgentTurnRefused].
 */
@Composable
internal fun rememberTurnRefusedManagerSuffixAction(
    subject: SystemNoticeSubject.AgentTurnRefused,
): (() -> Unit)? {
    val host = LocalThreadReminderNoticeHost.current ?: return null
    if (host.readOnlyProjection) return null
    val currentServerId = host.currentServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val agent = host.findAgent(subject.agentId) ?: return null
    val access =
        agentProfileAccessOf(
            agent = agent,
            currentUserId = host.currentUserId,
            currentServerId = currentServerId,
            editAgents = host.canEditAgents,
        )
    if (!canReadAgentActivity(access)) return null
    return remember(host, subject.agentId) {
        { host.onOpenAgentActivity(subject.agentId) }
    }
}
