package build.raft.app.shell

import build.raft.app.HomeMessageOpenRequest
import build.raft.app.RaftDownloadCenterLaunchInbox
import build.raft.app.RaftPendingDownloadCenterLaunch
import build.raft.app.RaftPendingSendPromptLink
import build.raft.app.RaftSendPromptLinkInbox
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ThreadRouteIdentity
import build.raft.app.agents.RaftAgentDmLinkInbox
import build.raft.app.agents.RaftPendingAgentDmLink
import build.raft.app.agents.RaftPendingSetupDialogLink
import build.raft.app.agents.RaftSetupDialogLinkInbox
import build.raft.app.cmp.host.RaftCmpPageArgs
import build.raft.app.data.SharedWindowNavigationCoordinator
import build.raft.app.data.WindowNavigationAction
import build.raft.app.data.WindowNavigationIntent
import build.raft.app.data.WindowNavigationReadiness
import build.raft.app.data.defaultNowMillis
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.settings.RaftDataExportLinkInbox
import build.raft.app.settings.RaftPendingDataExportLink
import build.raft.app.thread.RaftArtifactLinkInbox
import build.raft.app.thread.RaftExternalInviteLinkInbox
import build.raft.app.thread.RaftMessageLinkInbox
import build.raft.app.thread.RaftPendingArtifactLink
import build.raft.app.thread.RaftPendingExternalInviteLink
import build.raft.app.thread.RaftPendingMessageLink
import build.raft.app.thread.RaftServerJoinLinkInbox
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.dispatch
import build.raft.app.thread.parseThreadLaunchPayload
import build.raft.app.thread.raftMessageLinkShouldTake
import build.raft.app.thread.resolveThreadRouteIdentity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the app shell gives [RaftShellNavigationIntake]: its latest state, read when the intake
 * runs (not when the shell recomposes), and the actions only the shell can do.
 */
internal interface RaftShellNavigationIntakeHost {
    /** A pending message link may be taken: signed in, with a ready server ([raftMessageLinkShouldTake]). */
    fun messageLinkSessionReady(): Boolean

    /**
     * A link that opens a page of its own over whatever is shown and needs no Home (setup-dialog,
     * `/servers`) may be taken: a signed-in session that is not a cached restore. Unlike
     * [messageLinkSessionReady] it does not wait for the current server's setup admission, which
     * after a link switched to a server still in setup (no computers yet) blocks, or reads the
     * shell's frozen composition, and nothing would wake the intake again.
     */
    fun pageLinkSessionReady(): Boolean = messageLinkSessionReady()

    /**
     * Resolves a taken link for this account: the intent to open, or null when the shell showed
     * something else instead ("Message not found", a public preview).
     */
    suspend fun resolveMessageLink(taken: RaftPendingMessageLink): WindowNavigationIntent?

    /** Opens a taken Artifact link ([RaftArtifactLinkInbox]) in the in-app viewer, over whatever is shown. */
    fun openArtifactLink(taken: RaftPendingArtifactLink)

    /** Opens a taken external invite link ([RaftExternalInviteLinkInbox]) on the invite page, over whatever is shown. */
    fun openExternalInviteLink(taken: RaftPendingExternalInviteLink) {}

    /** Opens a taken server join link ([RaftServerJoinLinkInbox]) on the join page, over whatever is shown. */
    fun openServerJoinLink(taken: RaftPendingExternalInviteLink) {}

    /** Opens a taken send-prompt link ([RaftSendPromptLinkInbox]) as the Send-to-agent sheet. */
    fun openSendPromptLink(taken: RaftPendingSendPromptLink) {}

    /** Opens a taken data-export deep link ([RaftDataExportLinkInbox]) via Data & privacy WebView or browser fallback. */
    suspend fun openDataExportLink(taken: RaftPendingDataExportLink) {}

    /** Opens a taken agent-DM link ([RaftAgentDmLinkInbox]) by opening/creating the DM or falling back to the agent profile. */
    suspend fun openAgentDmLink(taken: RaftPendingAgentDmLink) {}

    /** Opens a taken setup-dialog link ([RaftSetupDialogLinkInbox]) as the Computers page with Add Computer / Create Agent. */
    suspend fun openSetupDialogLink(taken: RaftPendingSetupDialogLink) {}

    /** Opens a taken server picker link ([RaftServerPickerLinkInbox], `/servers`) as the choose-or-create server page. */
    fun openServerPickerLink(taken: RaftPendingServerPickerLink) {}

    /** Opens the in-app Download Center ([SETTINGS_STORAGE_PAGE]) from a platform notification tap. */
    fun openDownloadCenter(taken: RaftPendingDownloadCenterLaunch) {}

    /** The signed-in account's id, for a link that waits for another account; null when unknown. */
    fun currentAccountId(): String? = null

    /** The hosting window's shell instance id, for launches targeted at a specific window; null when unknown. */
    fun shellInstanceId(): String? = null

    /**
     * Which shell state runs the intake, for its logs: `home` (the shell's Home is composed) or
     * `setup_blocked` ([RaftSetupBlockedShellNavigationIntakeHost]).
     */
    val intakeMode: String get() = "home"

    /**
     * A pending link that needs Home names the server [serverSlug] while this shell cannot show
     * Home: switch to it when it is another server, so that server's Home mounts and takes the link.
     * Returns the outcome for the log (`switched`, `same_server`, `server_not_found`, ...); null when
     * this host never switches (the Home host: its Home shows or is on its way).
     */
    suspend fun switchToPendingLinkServer(serverSlug: String): String? = null

    /** The coordinator's readiness, or null while Home may not start (nothing advances). */
    fun readiness(): WindowNavigationReadiness?

    /** The conversation page on top of the shell (phone layout), or null (wide layout, none). */
    fun topPageRoute(): ThreadRouteIdentity?

    /**
     * Single-shot top-page lookup with optional structured diagnostics for miss logging.
     * Defaults to [topPageRoute] so existing test hosts need no changes.
     */
    fun checkTopPage(): RaftNavigationTopPageCheck = RaftNavigationTopPageCheck(route = topPageRoute())

    /**
     * Focuses [request.anchorMessageId] in-place inside the conversation already on top of the
     * stack when an incoming open was skipped as `already_top_page`.
     */
    fun focusTopConversationMessage(request: HomeMessageOpenRequest, source: String) {}

    /**
     * Something is about to open: closes the window's task surfaces ([RaftIncomingNavigationSignal]),
     * waiting for a running first send, and says whether one was open over the top page.
     */
    suspend fun closeIncomingNavigationCover(): Boolean = false

    /**
     * Observes live non-composition state flows (auth gate, selected server, Home state,
     * conversation directories, Activity state) and invokes [wake] whenever readiness or pending
     * shell targets may have changed — even while the app shell is covered and not recomposing.
     */
    suspend fun observeLiveUpdates(wake: () -> Unit) {}

    /**
     * Opens an Activity-tab notification target for [serverId]: switches servers if needed, selects
     * the Activity tab, and pops covering pages back to the shell root. Returns true once handled
     * (opened or dropped), or false to keep waiting while the session is not ready yet.
     */
    suspend fun openNotificationActivityTarget(serverId: String): Boolean = true

    /**
     * Opens an installed-App notification target ([serverId], [appId]): switches servers if needed,
     * clears stale pages above the shell root on server switch, and opens the Apps page. Returns
     * true once handled (opened or dropped), or false to keep waiting while the session is not ready.
     */
    suspend fun openNotificationAppTarget(serverId: String, appId: String): Boolean = true

    suspend fun perform(action: WindowNavigationAction)

    fun log(message: String)
}

/**
 * #4260: external message links ([RaftMessageLinkInbox]), external Artifact links
 * ([RaftArtifactLinkInbox], opened straight in the viewer) and notification opens are taken and
 * opened here, outside the app shell's composition. On a phone a conversation is its own page over
 * the shell, and a covered shell does not recompose, so an effect keyed on the pending link or a
 * notification tick waited until Back. This intake wakes on [enqueue] / [wake] and on every new
 * pending link instead, and opens through the window [coordinator] (its exactly-once marks
 * stay the only dedup of a request). An open whose conversation is already the top page is not
 * pushed again. Before anything opens, the window's task surfaces close
 * ([RaftShellNavigationIntakeHost.closeIncomingNavigationCover]); one that was open covered the
 * top page, so the open goes through even into the conversation under it (its message anchor).
 */
internal class RaftShellNavigationIntake(
    private val coordinator: SharedWindowNavigationCoordinator,
    private val inbox: RaftMessageLinkInbox = RaftMessageLinkInbox.Process,
    private val artifactInbox: RaftArtifactLinkInbox = RaftArtifactLinkInbox.Process,
    private val externalInviteInbox: RaftExternalInviteLinkInbox = RaftExternalInviteLinkInbox.Process,
    private val serverJoinInbox: RaftServerJoinLinkInbox = RaftServerJoinLinkInbox.Process,
    private val sendPromptInbox: RaftSendPromptLinkInbox = RaftSendPromptLinkInbox.Process,
    private val downloadCenterInbox: RaftDownloadCenterLaunchInbox = RaftDownloadCenterLaunchInbox.Process,
    private val dataExportInbox: RaftDataExportLinkInbox = RaftDataExportLinkInbox.Process,
    private val agentDmInbox: RaftAgentDmLinkInbox = RaftAgentDmLinkInbox.Process,
    private val setupDialogInbox: RaftSetupDialogLinkInbox = RaftSetupDialogLinkInbox.Process,
    private val serverPickerInbox: RaftServerPickerLinkInbox = RaftServerPickerLinkInbox.Process,
) {
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private val pendingActivityServerId = MutableStateFlow<String?>(null)
    private val pendingAppTarget = MutableStateFlow<Pair<String, String>?>(null)

    /** The last pending id per link kind logged as waiting for the session, so a wait logs once, not per wake. */
    private val notReadyLogged = mutableMapOf<String, Long>()

    /** The last pending id per link kind its server switch was asked for, so a link asks once. */
    private val serverSwitchAsked = mutableMapOf<String, Long>()

    /** Queues [intent] (a notification, banner or shortcut open) and wakes the intake. */
    fun enqueue(intent: WindowNavigationIntent): Boolean = coordinator.enqueue(intent).also { wake() }

    /** Queues an Activity-tab notification target for [serverId] and wakes the intake. */
    fun enqueueActivityTarget(serverId: String) {
        val normalized = serverId.trim().takeIf(String::isNotBlank) ?: return
        pendingActivityServerId.value = normalized
        wake()
    }

    /** Queues an installed-App notification target ([serverId], [appId]) and wakes the intake. */
    fun enqueueAppTarget(serverId: String, appId: String) {
        val normalizedServerId = serverId.trim().takeIf(String::isNotBlank) ?: return
        val normalizedAppId = appId.trim().takeIf(String::isNotBlank) ?: return
        pendingAppTarget.value = normalizedServerId to normalizedAppId
        wake()
    }

    /** Something the intake reads changed (session, Home, directory): try again. */
    fun wake() {
        wakeups.trySend(Unit)
    }

    /** Runs until cancelled (the shell's window goes away). */
    suspend fun run(host: RaftShellNavigationIntakeHost) {
        val identity = "shell=${host.shellInstanceId().orEmpty()} mode=${host.intakeMode}"
        host.log("navigation_intake_run_start $identity")
        try {
            runLoop(host)
        } finally {
            host.log("navigation_intake_run_stop $identity")
        }
    }

    private suspend fun runLoop(host: RaftShellNavigationIntakeHost) {
        coroutineScope {
            launch { coordinator.stateVersion.collect { wake() } }
            launch { host.observeLiveUpdates(::wake) }
            launch { inbox.pending.collect { pending -> if (pending != null) wake() } }
            launch { artifactInbox.pending.collect { pending -> if (pending != null) wake() } }
            launch { externalInviteInbox.pending.collect { pending -> if (pending != null) wake() } }
            launch { serverJoinInbox.pending.collect { pending -> if (pending != null) wake() } }
            launch { sendPromptInbox.pending.collect { pending -> if (pending != null) wake() } }
            launch { downloadCenterInbox.pending.collect { pending -> if (pending != null) wake() } }
            launch { dataExportInbox.pending.collect { pending -> if (pending != null) wake() } }
            launch { agentDmInbox.pending.collect { pending -> if (pending != null) wake() } }
            launch {
                setupDialogInbox.pending.collect { pending ->
                    if (pending != null) {
                        host.log("setup_dialog_link_wake id=${pending.id} mode=${host.intakeMode}")
                        wake()
                    }
                }
            }
            launch {
                serverPickerInbox.pending.collect { pending ->
                    if (pending != null) {
                        host.log("server_picker_link_wake id=${pending.id} mode=${host.intakeMode}")
                        wake()
                    }
                }
            }
            for (ignored in wakeups) {
                takeArtifactLink(host)?.let { taken ->
                    host.closeIncomingNavigationCover()
                    host.openArtifactLink(taken)
                }
                takeExternalInviteLink(host)?.let { taken ->
                    host.closeIncomingNavigationCover()
                    host.openExternalInviteLink(taken)
                }
                takeServerJoinLink(host)?.let { taken ->
                    host.closeIncomingNavigationCover()
                    host.openServerJoinLink(taken)
                }
                takeSendPromptLink(host)?.let { taken ->
                    host.closeIncomingNavigationCover()
                    host.openSendPromptLink(taken)
                }
                takeDataExportLink(host)?.let { taken ->
                    host.closeIncomingNavigationCover()
                    launch { host.openDataExportLink(taken) }
                }
                val agentDmTaken = takeAgentDmLink(host)
                if (agentDmTaken != null) {
                    host.closeIncomingNavigationCover()
                    launch { host.openAgentDmLink(agentDmTaken) }
                } else {
                    agentDmLinkServerToSwitchTo(host)?.let { (id, serverSlug) ->
                        launch {
                            val result = host.switchToPendingLinkServer(serverSlug) ?: return@launch
                            host.log("agent_dm_link_server_switch id=$id result=$result mode=${host.intakeMode}")
                        }
                    }
                }
                takeSetupDialogLink(host)?.let { taken ->
                    host.closeIncomingNavigationCover()
                    launch { host.openSetupDialogLink(taken) }
                }
                takeServerPickerLink(host)?.let { taken ->
                    host.closeIncomingNavigationCover()
                    host.openServerPickerLink(taken)
                }
                takeDownloadCenterLaunch(host)?.let { taken ->
                    host.closeIncomingNavigationCover()
                    host.openDownloadCenter(taken)
                }
                takeMessageLink(host)?.let { taken ->
                    launch {
                        val intent = host.resolveMessageLink(taken) ?: return@launch
                        val enqueued = enqueue(intent)
                        host.log(
                            "window_navigation_received source=${intent.source} enqueued=$enqueued " +
                                "targetServerId=${intent.serverId}"
                        )
                    }
                }
                pendingActivityServerId.value?.let { targetServerId ->
                    if (host.openNotificationActivityTarget(targetServerId)) {
                        pendingActivityServerId.compareAndSet(targetServerId, null)
                    }
                }
                pendingAppTarget.value?.let { target ->
                    if (host.openNotificationAppTarget(target.first, target.second)) {
                        pendingAppTarget.compareAndSet(target, null)
                    }
                }
                advance(host)
            }
        }
    }

    /**
     * Whether a pending link of [kind] may be taken now ([ready]); when not, says so once per
     * pending [id] (`<kind>_take_skipped reason=session_not_ready`) instead of returning silently.
     */
    private fun sessionReadyFor(kind: String, id: Long, ready: Boolean, host: RaftShellNavigationIntakeHost): Boolean {
        if (ready) return true
        if (notReadyLogged[kind] != id) {
            notReadyLogged[kind] = id
            host.log("${kind}_take_skipped id=$id reason=session_not_ready")
        }
        return false
    }

    private fun takeMessageLink(host: RaftShellNavigationIntakeHost): RaftPendingMessageLink? {
        val pending = inbox.pending.value ?: return null
        val ready = host.messageLinkSessionReady()
        if (!raftMessageLinkShouldTake(pending, ready)) {
            sessionReadyFor("message_link", pending.id, ready, host)
            return null
        }
        val taken = inbox.take(pending.id)
        if (taken == null) {
            host.log("message_link_take_skipped id=${pending.id} reason=taken_replaced_or_expired")
            return null
        }
        host.log("message_link_take id=${taken.id} source=${taken.source}")
        return taken
    }

    private fun takeArtifactLink(host: RaftShellNavigationIntakeHost): RaftPendingArtifactLink? {
        val pending = artifactInbox.pending.value ?: return null
        if (!sessionReadyFor("artifact_link", pending.id, host.messageLinkSessionReady(), host)) return null
        val taken = artifactInbox.take(pending.id)
        if (taken == null) {
            host.log("artifact_link_take_skipped id=${pending.id} reason=taken_replaced_or_expired")
            return null
        }
        host.log("artifact_link_take id=${taken.id} source=${taken.source}")
        return taken
    }

    private fun takeExternalInviteLink(host: RaftShellNavigationIntakeHost): RaftPendingExternalInviteLink? {
        val pending = externalInviteInbox.pending.value ?: return null
        if (!sessionReadyFor("external_invite_link", pending.id, host.messageLinkSessionReady(), host)) return null
        // Switch account: still the account it isn't for (signing out is under way); keep waiting.
        val account = host.currentAccountId()
        if (pending.notForAccountId != null && (account == null || account == pending.notForAccountId)) return null
        val taken = externalInviteInbox.take(pending.id)
        if (taken == null) {
            host.log("external_invite_link_take_skipped id=${pending.id} reason=taken_replaced_or_expired")
            return null
        }
        host.log("external_invite_link_take id=${taken.id} source=${taken.source}")
        return taken
    }

    private fun takeServerJoinLink(host: RaftShellNavigationIntakeHost): RaftPendingExternalInviteLink? {
        val pending = serverJoinInbox.pending.value ?: return null
        if (!sessionReadyFor("server_join_link", pending.id, host.messageLinkSessionReady(), host)) return null
        val taken = serverJoinInbox.take(pending.id)
        if (taken == null) {
            host.log("server_join_link_take_skipped id=${pending.id} reason=taken_replaced_or_expired")
            return null
        }
        host.log("server_join_link_take id=${taken.id} source=${taken.source}")
        return taken
    }

    private fun takeSendPromptLink(host: RaftShellNavigationIntakeHost): RaftPendingSendPromptLink? {
        val pending = sendPromptInbox.pending.value ?: return null
        if (!sessionReadyFor("send_prompt_link", pending.id, host.messageLinkSessionReady(), host)) return null
        val taken = sendPromptInbox.take(pending.id)
        if (taken == null) {
            host.log("send_prompt_link_take_skipped id=${pending.id} reason=taken_replaced_or_expired")
            return null
        }
        host.log("send_prompt_link_take id=${taken.id} source=${taken.source}")
        return taken
    }

    private fun takeDataExportLink(host: RaftShellNavigationIntakeHost): RaftPendingDataExportLink? {
        val pending = dataExportInbox.pending.value ?: return null
        if (!sessionReadyFor("data_export_link", pending.id, host.messageLinkSessionReady(), host)) return null
        val taken = dataExportInbox.take(pending.id)
        if (taken == null) {
            host.log("data_export_link_take_skipped id=${pending.id} reason=taken_replaced_or_expired")
            return null
        }
        host.log("data_export_link_take id=${taken.id} source=${taken.source}")
        return taken
    }

    private fun takeAgentDmLink(host: RaftShellNavigationIntakeHost): RaftPendingAgentDmLink? {
        val pending = agentDmInbox.pending.value ?: return null
        if (!sessionReadyFor("agent_dm_link", pending.id, host.messageLinkSessionReady(), host)) return null
        val taken = agentDmInbox.take(pending.id)
        if (taken == null) {
            host.log("agent_dm_link_take_skipped id=${pending.id} reason=taken_replaced_or_expired")
            return null
        }
        host.log("agent_dm_link_take id=${taken.id} source=${taken.source}")
        return taken
    }

    /**
     * A pending agent-DM link this shell cannot take for want of Home while signed in (the current
     * server's setup blocks it): its id and server, once per link, for
     * [RaftShellNavigationIntakeHost.switchToPendingLinkServer].
     */
    private fun agentDmLinkServerToSwitchTo(host: RaftShellNavigationIntakeHost): Pair<Long, String>? {
        val pending = agentDmInbox.pending.value ?: return null
        if (host.messageLinkSessionReady() || !host.pageLinkSessionReady()) return null
        if (serverSwitchAsked["agent_dm_link"] == pending.id) return null
        serverSwitchAsked["agent_dm_link"] = pending.id
        return pending.id to pending.link.serverSlug
    }

    private fun takeSetupDialogLink(host: RaftShellNavigationIntakeHost): RaftPendingSetupDialogLink? {
        val pending = setupDialogInbox.pending.value ?: return null
        if (!sessionReadyFor("setup_dialog_link", pending.id, host.pageLinkSessionReady(), host)) return null
        val taken = setupDialogInbox.take(pending.id)
        if (taken == null) {
            host.log("setup_dialog_link_take_skipped id=${pending.id} reason=taken_replaced_or_expired")
            return null
        }
        host.log("setup_dialog_link_take id=${taken.id} source=${taken.source}")
        return taken
    }

    private fun takeServerPickerLink(host: RaftShellNavigationIntakeHost): RaftPendingServerPickerLink? {
        val pending = serverPickerInbox.pending.value ?: return null
        if (!sessionReadyFor("server_picker_link", pending.id, host.pageLinkSessionReady(), host)) return null
        val taken = serverPickerInbox.take(pending.id)
        if (taken == null) {
            host.log("server_picker_link_take_skipped id=${pending.id} reason=taken_replaced_or_expired")
            return null
        }
        host.log("server_picker_link_take id=${taken.id} source=${taken.source}")
        return taken
    }

    private fun takeDownloadCenterLaunch(host: RaftShellNavigationIntakeHost): RaftPendingDownloadCenterLaunch? {
        val pending = downloadCenterInbox.pending.value ?: return null
        if (!sessionReadyFor("download_center_launch", pending.id, host.messageLinkSessionReady(), host)) return null
        val hostShellId = host.shellInstanceId()?.trim()?.takeIf(String::isNotEmpty)
        if (pending.targetShellInstanceId != null && pending.targetShellInstanceId != hostShellId) {
            return null
        }
        val taken = downloadCenterInbox.take(pending.id, hostShellId)
        if (taken == null) {
            host.log("download_center_launch_take_skipped id=${pending.id} reason=taken_replaced_or_expired")
            return null
        }
        host.log("download_center_launch_take id=${taken.id} source=${taken.source}")
        return taken
    }

    private suspend fun advance(host: RaftShellNavigationIntakeHost) {
        while (true) {
            if (!coordinator.hasPendingRequest()) return
            val readiness = host.readiness() ?: return
            val action = coordinator.advance(readiness) ?: return
            // A task surface is a window over the top page, not a page: it closes first, and the
            // page under it is not what the reader sees, so a link into it still opens (its anchor).
            val covered =
                (action is WindowNavigationAction.OpenConversation || action is WindowNavigationAction.Reject) &&
                    host.closeIncomingNavigationCover()
            val topPageCheck =
                if (action is WindowNavigationAction.OpenConversation && !covered && !action.switchedServer) {
                    host.checkTopPage()
                } else {
                    null
                }
            if (
                action is WindowNavigationAction.OpenConversation &&
                !covered &&
                !action.switchedServer &&
                raftWindowNavigationTargetIsTopPage(action.request, topPageCheck?.route)
            ) {
                host.log(
                    "window_navigation_open_skipped reason=already_top_page source=${action.intent.source} " +
                        "threadId=${action.request.conversationIdentity.threadId.value}"
                )
                if (!action.request.anchorMessageId.isNullOrBlank()) {
                    host.focusTopConversationMessage(action.request, action.intent.source)
                }
                continue
            }
            if (action is WindowNavigationAction.OpenConversation) {
                val targetRoute = action.request.conversationIdentity.resolveThreadRouteIdentity()
                val detail = topPageCheck?.diagnostics?.takeIf(String::isNotBlank)?.let { " $it" }.orEmpty()
                host.log(
                    "window_navigation_top_page_miss source=${action.intent.source} covered=$covered " +
                        "targetInstance=${targetRoute.instanceKey} " +
                        "targetTimeline=${targetRoute.timelineChannelId.orEmpty()} " +
                        "topInstance=${topPageCheck?.route?.instanceKey.orEmpty()} " +
                        "topTimeline=${topPageCheck?.route?.timelineChannelId.orEmpty()}$detail"
                )
            }
            host.perform(action)
        }
    }
}

/**
 * The intake's host while the app shell shows the current server's setup instead of Home
 * (`RaftAppShellReadyContent` returns at the setup admission gate, before the Home host's effect).
 *
 * Jony, iOS 1.43.0: the recap's "Add computer" switched to a server with no computers; the shell's
 * setup admission then blocked Home, the Home host's effect left the composition and with it the
 * only running intake, so the recap's "Create agent" logged `raft_link_tap` and nothing else.
 * This host keeps the intake running there: the links that open a page of their own (setup dialog,
 * `/servers`) are taken and opened; every link or notification target that needs Home waits for
 * the Home host (never taken, never cleared here) and says so once. An agent-DM link into another
 * server (the recap's "Say hi") switches to that server, whose Home then takes it; into this server,
 * or one whose setup blocks Home too, it keeps waiting.
 */
internal class RaftSetupBlockedShellNavigationIntakeHost(
    private val signedIn: () -> Boolean,
    private val openSetupDialog: suspend (RaftPendingSetupDialogLink) -> Unit,
    private val openServerPicker: (RaftPendingServerPickerLink) -> Unit,
    private val closeCover: suspend () -> Boolean,
    private val switchToServer: suspend (serverSlug: String) -> String,
    private val shellId: String?,
    private val observeLive: suspend (wake: () -> Unit) -> Unit,
    private val logger: (String) -> Unit,
) : RaftShellNavigationIntakeHost {
    override val intakeMode: String get() = "setup_blocked"

    override fun messageLinkSessionReady(): Boolean = false

    override fun pageLinkSessionReady(): Boolean = signedIn()

    // Never called: nothing that needs Home is taken while messageLinkSessionReady is false.
    override suspend fun resolveMessageLink(taken: RaftPendingMessageLink): WindowNavigationIntent? = null

    override fun openArtifactLink(taken: RaftPendingArtifactLink) {}

    override suspend fun openSetupDialogLink(taken: RaftPendingSetupDialogLink) = openSetupDialog(taken)

    override fun openServerPickerLink(taken: RaftPendingServerPickerLink) = openServerPicker(taken)

    override fun shellInstanceId(): String? = shellId

    override fun readiness(): WindowNavigationReadiness? = null

    override fun topPageRoute(): ThreadRouteIdentity? = null

    override suspend fun closeIncomingNavigationCover(): Boolean = closeCover()

    // An agent-DM link into another server switches there; that server's Home host then takes it.
    override suspend fun switchToPendingLinkServer(serverSlug: String): String = switchToServer(serverSlug)

    override suspend fun observeLiveUpdates(wake: () -> Unit) = observeLive(wake)

    // A notification's Activity / App target needs Home: it stays queued for the Home host.
    override suspend fun openNotificationActivityTarget(serverId: String): Boolean = false

    override suspend fun openNotificationAppTarget(serverId: String, appId: String): Boolean = false

    override suspend fun perform(action: WindowNavigationAction) {}

    override fun log(message: String) = logger(message)
}

/**
 * Whether [candidate] and [target] identify the same conversation surface (instance key,
 * canonical timeline channel id, or reply-thread parent key for unresolved 0-reply threads).
 */
internal fun raftThreadRoutesMatch(
    candidate: ThreadRouteIdentity?,
    target: ThreadRouteIdentity?,
): Boolean {
    if (candidate == null || target == null) return false
    if (target.instanceKey.isNotBlank() && target.instanceKey == candidate.instanceKey) return true
    val timeline = target.timelineChannelId
    if (timeline != null && timeline == candidate.timelineChannelId) return true
    return target.surfaceKind == RaftThreadSurfaceKind.ReplyThread &&
        candidate.surfaceKind == RaftThreadSurfaceKind.ReplyThread &&
        !target.parentKey.isNullOrBlank() &&
        target.parentKey == candidate.parentKey
}

/** The conversation [request] opens is the page already on top ([topPageRoute]): pushing it would stack it twice. */
internal fun raftWindowNavigationTargetIsTopPage(request: HomeMessageOpenRequest, topPageRoute: ThreadRouteIdentity?): Boolean =
    raftThreadRoutesMatch(
        candidate = topPageRoute,
        target = request.conversationIdentity.resolveThreadRouteIdentity(),
    )

/**
 * Conversation route of a host's authoritative top page ([RaftCmpNavigator.topPage]), or null when
 * the top page is not a conversation page (`THREAD_PAGE`) or carries no valid thread route.
 */
internal fun raftTopPageThreadRouteOrNull(topPage: RaftCmpPageArgs): ThreadRouteIdentity? {
    if (topPage.pageName != THREAD_PAGE) return null
    val payloadText = (topPage.pageData["payload"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (payloadText.isNullOrBlank()) return null
    val instanceId = (topPage.pageData["instanceId"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    return parseThreadLaunchPayload(payloadText, instanceId)?.resolveThreadRouteIdentity()
}

/** Result of [RaftShellNavigationIntakeHost.checkTopPage], carrying both the resolved route and miss diagnostics. */
internal data class RaftNavigationTopPageCheck(
    val route: ThreadRouteIdentity?,
    val diagnostics: String = "",
)

/**
 * Resolves the single-pane top conversation route for [RaftShellNavigationIntake]:
 * - Active wide split-pane layout ([wideSplitPaneActive] == true, i.e., desktop mode enabled AND
 *   the window is currently in [RaftAdaptivePaneLayout.DualPane]) returns null because the split
 *   pane updates its detail slot in place. Never pass the raw user preference toggle alone: it
 *   defaults to true on compact phones.
 * - When the host reports its authoritative top stack page ([hostTopPage] != null), use it
 *   exclusively — surviving app backgrounding, native pops, and cancelled interactive swipes,
 *   and never falling back to a stale [fallbackVisibleRoute] when a non-conversation page sits on top.
 * - Fall back to [fallbackVisibleRoute] only when the host does not report [hostTopPage].
 */
internal fun raftResolveNavigationTopPageRoute(
    wideSplitPaneActive: Boolean,
    hostTopPage: RaftCmpPageArgs?,
    fallbackVisibleRoute: () -> ThreadRouteIdentity?,
): ThreadRouteIdentity? =
    when {
        wideSplitPaneActive -> null
        hostTopPage != null -> raftTopPageThreadRouteOrNull(hostTopPage)
        else -> fallbackVisibleRoute()
    }

/** One-shot request to focus [messageId] inside the conversation already sitting on top of the stack. */
internal data class RaftTopPageConversationFocusRequest(
    val nonce: Long,
    val targetRoute: ThreadRouteIdentity,
    val messageId: String,
    val source: String,
)

/** Outcome of [RaftTopPageConversationFocusSignal.dispatch]. */
internal data class RaftTopPageFocusDispatchResult(
    val request: RaftTopPageConversationFocusRequest,
    val deliveredImmediately: Boolean,
)

/**
 * Shell-scoped signal (owned by [SharedForegroundBannerStore]) that routes an in-place message
 * focus from [RaftShellNavigationIntake] (`already_top_page`) to the live standalone [ThreadPage]
 * already mounted on top of the stack.
 *
 * - Delivers immediately to the topmost matching registered standalone page (even while the app is
 *   returning from background and Compose `active` has not flipped back to `true` yet).
 * - If the matching top page was just pushed onto the host stack and has not run its first
 *   `DisposableEffect` yet, holds a single short-lived, TTL-bounded pending request that is
 *   consumed atomically at most once when that matching page registers — and cleared on any fresh
 *   conversation open or session reset so stale requests never replay into unrelated or future opens.
 */
internal class RaftTopPageConversationFocusSignal(
    private val nowEpochMillis: () -> Long = ::defaultNowMillis,
    private val pendingTtlMillis: Long = DefaultPendingTtlMillis,
) {
    fun interface Target {
        /** Accepts [request] and dispatches the in-place jump/focus; returns true if handled. */
        fun focusMessage(request: RaftTopPageConversationFocusRequest): Boolean
    }

    private class Entry(
        val routeProvider: () -> ThreadRouteIdentity,
        val target: Target,
    )

    private data class PendingEntry(
        val request: RaftTopPageConversationFocusRequest,
        val expiresAtEpochMillis: Long,
    )

    private val lock = SynchronizedObject()
    private val entries = LinkedHashSet<Entry>()
    private var entriesVersion = 0L
    private var nextNonce = 0L
    private var pending: PendingEntry? = null

    /** Registers a mounted standalone conversation target until the returned disposer runs. */
    fun register(
        routeProvider: () -> ThreadRouteIdentity,
        target: Target,
    ): () -> Unit {
        val entry = Entry(routeProvider, target)
        val pendingToDeliver =
            synchronized(lock) {
                entries.add(entry)
                entriesVersion += 1L
                takeMatchingPendingLocked(routeProvider())
            }
        if (pendingToDeliver != null) {
            target.focusMessage(pendingToDeliver)
        }
        return {
            synchronized(lock) {
                entries.remove(entry)
            }
        }
    }

    /**
     * Dispatches an in-place focus for [messageId] to the topmost mounted target matching
     * [targetRoute], or stages a short-lived one-shot pending request if the pushed top page has
     * not registered yet. Returns null when [messageId] is blank.
     */
    fun dispatch(
        targetRoute: ThreadRouteIdentity,
        messageId: String,
        source: String,
    ): RaftTopPageFocusDispatchResult? {
        val normalizedMessageId = messageId.trim().takeIf(String::isNotBlank) ?: return null
        val (request, initialCandidates, initialVersion) =
            synchronized(lock) {
                val created =
                    RaftTopPageConversationFocusRequest(
                        nonce = ++nextNonce,
                        targetRoute = targetRoute,
                        messageId = normalizedMessageId,
                        source = source,
                    )
                pending = null
                Triple(created, entries.toList().asReversed(), entriesVersion)
            }
        if (deliverToFirstMatching(initialCandidates, targetRoute, request)) {
            return RaftTopPageFocusDispatchResult(request = request, deliveredImmediately = true)
        }
        var seenVersion = initialVersion
        val tried = initialCandidates.toHashSet()
        while (true) {
            val nextBatch =
                synchronized(lock) {
                    if (nextNonce != request.nonce) {
                        // A newer dispatch superseded this one.
                        return RaftTopPageFocusDispatchResult(request = request, deliveredImmediately = false)
                    }
                    if (entriesVersion == seenVersion) {
                        pending =
                            PendingEntry(
                                request = request,
                                expiresAtEpochMillis = nowEpochMillis() + pendingTtlMillis,
                            )
                        null
                    } else {
                        seenVersion = entriesVersion
                        entries.toList().asReversed().filter { it !in tried }
                    }
                } ?: return RaftTopPageFocusDispatchResult(request = request, deliveredImmediately = false)
            tried.addAll(nextBatch)
            if (deliverToFirstMatching(nextBatch, targetRoute, request)) {
                return RaftTopPageFocusDispatchResult(request = request, deliveredImmediately = true)
            }
        }
    }

    /** Drops any unconsumed mounting-window pending request (e.g. before opening a fresh page). */
    fun clearPending() {
        synchronized(lock) {
            pending = null
        }
    }

    /** Clears pending state on shell/session reset. Mounted entries clean up via their disposers. */
    fun clear() {
        clearPending()
    }

    private fun deliverToFirstMatching(
        candidates: List<Entry>,
        targetRoute: ThreadRouteIdentity,
        request: RaftTopPageConversationFocusRequest,
    ): Boolean {
        for (entry in candidates) {
            if (!raftThreadRoutesMatch(entry.routeProvider(), targetRoute)) continue
            if (entry.target.focusMessage(request)) return true
        }
        return false
    }

    private fun takeMatchingPendingLocked(candidateRoute: ThreadRouteIdentity): RaftTopPageConversationFocusRequest? {
        val current = pending ?: return null
        if (nowEpochMillis() > current.expiresAtEpochMillis) {
            pending = null
            return null
        }
        if (!raftThreadRoutesMatch(candidateRoute, current.request.targetRoute)) {
            return null
        }
        pending = null
        return current.request
    }

    companion object {
        internal const val DefaultPendingTtlMillis: Long = 5_000L
    }
}

/**
 * "Something is about to open in this window" (a message link, a notification or banner open, an
 * app shortcut, an Artifact / invite / join link), one per window ([SharedForegroundBannerStore]).
 * A task opened without a page of its own ([TaskOpenSurface]: a pending task's empty conversation,
 * a legacy panel) is a window dialog over its host page, not a page of the stack, so
 * [RaftShellNavigationIntake] pushed under it, or skipped a link into the conversation under it
 * as "already the top page". Open surfaces register here; [closeAll] closes them before the open.
 */
internal class RaftIncomingNavigationSignal {
    fun interface Surface {
        /** Closes this surface if it is open (it may wait for a running send first); true when it was. */
        suspend fun closeForIncomingNavigation(): Boolean
    }

    private class Entry(val surface: Surface)

    private val lock = SynchronizedObject()
    private val entries = LinkedHashSet<Entry>()

    /** Adds [surface] until the returned function is called. */
    fun register(surface: Surface): () -> Unit {
        val entry = Entry(surface)
        synchronized(lock) { entries.add(entry) }
        return { synchronized(lock) { entries.remove(entry) } }
    }

    /** Closes every registered surface; true when any was open. */
    suspend fun closeAll(): Boolean {
        val current = synchronized(lock) { entries.toList() }
        var anyOpen = false
        for (entry in current) {
            if (entry.surface.closeForIncomingNavigation()) anyOpen = true
        }
        return anyOpen
    }
}
