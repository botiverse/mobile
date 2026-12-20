package build.raft.app.shell

import build.raft.app.RaftSendPromptLink
import build.raft.app.RaftSendPromptLinkInbox
import build.raft.app.agents.RaftAgentDmLink
import build.raft.app.agents.RaftAgentDmLinkInbox
import build.raft.app.agents.RaftSetupDialogLink
import build.raft.app.agents.RaftSetupDialogLinkInbox
import build.raft.app.agents.parseRaftAgentDmLink
import build.raft.app.agents.parseRaftSetupDialogLink
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.RaftClientConfigAppHosts
import build.raft.app.parseRaftSendPromptLink
import build.raft.app.settings.RaftDataExportLink
import build.raft.app.settings.RaftDataExportLinkInbox
import build.raft.app.settings.parseRaftDataExportLink
import build.raft.app.submit
import build.raft.app.thread.RaftExternalInviteLinkInbox
import build.raft.app.thread.RaftMessageLink
import build.raft.app.thread.RaftMessageLinkInbox
import build.raft.app.thread.parseRaftArtifactDeepLink
import build.raft.app.thread.parseRaftExternalInviteLink
import build.raft.app.thread.parseRaftMessageLink
import build.raft.app.thread.parseRaftServerJoinLink
import build.raft.app.thread.raftOwnWebLinkPath
import kotlin.time.Clock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Where a link to one of Raft's own pages opens when it is tapped in the app: in a message, a
 * description, a card, or an Artifact's page. On the web a Raft page opens in Raft, never in a
 * browser tab (slock `packages/shared/src/linkRouter.ts`, target `raft`; #proj-workspace:#290), so a
 * page the app has a screen for opens that screen; the others go to the web page.
 *
 * The hosts are a message link's ([parseRaftMessageLink]): production, the client config's
 * `appHosts`, and exactly the Developer environment's web URL (AGENTS.md "Environment Web Link URL
 * Rule"). A host written with the dot of a fully-qualified name (`app.raft.build.`) is the same host
 * (slock #14798). A link on another environment's host is not Raft's here: it stays a web link.
 */
internal sealed interface RaftOwnLinkRoute {
    /**
     * `/s/<slug>/channel|dm/<id>` with or without `msg` / `thread`: the shell resolves it as an
     * external link ([RaftMessageLinkResolver]): the account's server for `<slug>`, the conversation,
     * a task's own conversation as the task (slock #14960), the not-found page, a public preview.
     */
    data class Conversation(val link: RaftMessageLink) : RaftOwnLinkRoute

    /** An Artifact's address ([parseRaftArtifactDeepLink]): the in-app viewer. */
    data class Artifact(val target: ArtifactLinkTarget) : RaftOwnLinkRoute

    /** A server join link (`/join/<token>`, [parseRaftServerJoinLink]): the join page. */
    data class ServerJoin(val token: String) : RaftOwnLinkRoute

    /** An external channel invite (`/external-invite/<token>`, [parseRaftExternalInviteLink]): the invite page. */
    data class ExternalInvite(val token: String) : RaftOwnLinkRoute

    /** A send-prompt link (`?dialog=send-prompt&prompt=<text>`, [parseRaftSendPromptLink]): the native sheet. */
    data class SendPrompt(val link: RaftSendPromptLink) : RaftOwnLinkRoute

    /** A data-export deep link (`/?data_export=<id>`, [parseRaftDataExportLink]): Data & privacy surface. */
    data class DataExport(val link: RaftDataExportLink) : RaftOwnLinkRoute

    /** An agent-DM link (`/s/<slug>/agent/<id>?intent=dm` or `/s/<slug>/members?profile=agent:<id>&intent=dm`, [parseRaftAgentDmLink]). */
    data class AgentDm(val link: RaftAgentDmLink) : RaftOwnLinkRoute

    /** A setup-dialog link (`/s/<slug>/…?dialog=add-computer|create-agent`, [parseRaftSetupDialogLink]): the Computers page with that dialog. */
    data class SetupDialog(val link: RaftSetupDialogLink) : RaftOwnLinkRoute

    /**
     * The server picker (`/servers`, any query; [parseRaftServerPickerLink]): the app's own
     * choose-or-create server page, as web's `ServerSelectionPage` lists the account's servers and
     * offers Create server (the 2026 recap's short version for someone with no server of their own).
     */
    data object ServerPicker : RaftOwnLinkRoute

    /** A Raft page the app has no screen to open from a link: its web page ([RaftLinkOpenIntent.RaftWebPage]). */
    data class WebPage(val reason: RaftOwnLinkWebPageReason) : RaftOwnLinkRoute
}

/** Why a Raft page stays a web page (logged; the PR lists them). */
internal enum class RaftOwnLinkWebPageReason {
    /**
     * A conversation link with a non-task-conversation or malformed `task=` query parameter
     * (e.g. legacy `task=1`, message-keyed `task=<channel>:<msg>`, or mismatched scope channel).
     * Valid task-conversation links (`task=<channel>:task:<taskId>`, slock #16576) route natively
     * through [RaftOwnLinkRoute.Conversation]; dropping an unrecognized `task=` would lose the panel.
     */
    TaskPanel,

    /**
     * Any other page: Settings, profiles (`agent/`, `human/`, `computer/`), the server's lists
     * (`tasks`, `saved`, `activity`, `search`, `members`, `computers`, `apps`, `artifacts` without an
     * Artifact, `drafts`, …), `/servers/<id>/…` (upgrade included), sign-in pages. The app has screens for several of them, but
     * no identity-only route a link can open them by (each is opened from the app's own lists).
     */
    NoInAppRoute,
}

/**
 * [url]'s [RaftOwnLinkRoute], or null when it is not on one of Raft's own origins (an outside link,
 * which the link setting decides). [configuredWebUrl] is the Developer environment's web URL.
 */
internal fun raftOwnLinkRoute(
    url: String,
    configuredWebUrl: String?,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): RaftOwnLinkRoute? {
    if (raftOwnWebLinkPath(url, configuredWebUrl, appHosts) == null) return null
    parseRaftSendPromptLink(url, configuredWebUrl, appHosts, allowRelative = false)?.let {
        return RaftOwnLinkRoute.SendPrompt(it)
    }
    parseRaftDataExportLink(url, configuredWebUrl, appHosts)?.let {
        return RaftOwnLinkRoute.DataExport(it)
    }
    parseRaftAgentDmLink(url, configuredWebUrl, appHosts)?.let {
        return RaftOwnLinkRoute.AgentDm(it)
    }
    parseRaftSetupDialogLink(url, configuredWebUrl, appHosts)?.let {
        return RaftOwnLinkRoute.SetupDialog(it)
    }
    if (parseRaftServerPickerLink(url, configuredWebUrl, appHosts)) return RaftOwnLinkRoute.ServerPicker
    parseRaftArtifactDeepLink(url, configuredWebUrl, appHosts)?.let { return RaftOwnLinkRoute.Artifact(it) }
    parseRaftServerJoinLink(url, configuredWebUrl, appHosts)?.let { return RaftOwnLinkRoute.ServerJoin(it) }
    parseRaftExternalInviteLink(url, configuredWebUrl, appHosts)?.let { return RaftOwnLinkRoute.ExternalInvite(it) }
    parseRaftMessageLink(url, configuredWebUrl, appHosts)?.let { link ->
        return RaftOwnLinkRoute.Conversation(link)
    }
    if (url.raftLinkHasTaskPanel() && url.withoutTaskQueryParam()?.let { parseRaftMessageLink(it, configuredWebUrl, appHosts) } != null) {
        return RaftOwnLinkRoute.WebPage(RaftOwnLinkWebPageReason.TaskPanel)
    }
    return RaftOwnLinkRoute.WebPage(RaftOwnLinkWebPageReason.NoInAppRoute)
}

/**
 * Whether [url] is the server picker on one of Raft's own origins: the path exactly `/servers`
 * (a trailing `/` allowed), any query and fragment. Never `/servers/<id>/…` (`/servers/<id>/upgrade`
 * is an App Store restricted purchase page) and never an encoded path.
 */
internal fun parseRaftServerPickerLink(
    url: String,
    configuredWebUrl: String?,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): Boolean {
    val raw = url.trim()
    if (raw.isEmpty() || raw.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f } || '\\' in raw) return false
    val path = raftOwnWebLinkPath(raw, configuredWebUrl, appHosts)?.path ?: return false
    return path == "/servers" || path == "/servers/"
}

/** A server picker link waiting for a ready app shell. */
internal data class RaftPendingServerPickerLink(
    val id: Long,
    val receivedAtEpochMillis: Long,
    val source: String,
)

/**
 * The process-wide single slot for a server picker link ([RaftOwnLinkRoute.ServerPicker]), as
 * [RaftSetupDialogLinkInbox]: newest wins, taken once by a shell with a ready session, dropped after
 * [ttlMillis].
 */
internal class RaftServerPickerLinkInbox(
    private val nowEpochMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val ttlMillis: Long = RaftMessageLinkInbox.DefaultTtlMillis,
) {
    private val lock = SynchronizedObject()
    private var nextId = 1L
    private val mutablePending = MutableStateFlow<RaftPendingServerPickerLink?>(null)
    val pending: StateFlow<RaftPendingServerPickerLink?> = mutablePending.asStateFlow()

    fun submit(source: String): RaftPendingServerPickerLink = synchronized(lock) {
        RaftPendingServerPickerLink(id = nextId++, receivedAtEpochMillis = nowEpochMillis(), source = source)
            .also { mutablePending.value = it }
    }

    /** Takes the pending link [id]; null when already taken, replaced, or expired (then cleared). */
    fun take(id: Long): RaftPendingServerPickerLink? = synchronized(lock) {
        val current = mutablePending.value?.takeIf { it.id == id } ?: return null
        mutablePending.value = null
        current.takeIf { nowEpochMillis() - it.receivedAtEpochMillis <= ttlMillis }
    }

    fun clear() = synchronized(lock) { mutablePending.value = null }

    companion object {
        /** The slot link taps and every app shell share. */
        val Process: RaftServerPickerLinkInbox = RaftServerPickerLinkInbox()
    }
}

/** Whether [this] carries a non-empty `task` query value. */
private fun String.raftLinkHasTaskPanel(): Boolean =
    trim().substringBefore('#').substringAfter('?', "").split('&').any { part ->
        part.substringBefore('=') == "task" && part.substringAfter('=', "").isNotEmpty()
    }

/** [this] with any `task=` query entries removed, or null when no query existed. */
private fun String.withoutTaskQueryParam(): String? {
    val trimmed = trim()
    val beforeFragment = trimmed.substringBefore('#')
    val queryStart = beforeFragment.indexOf('?')
    if (queryStart < 0) return null
    val base = beforeFragment.substring(0, queryStart)
    val kept =
        beforeFragment.substring(queryStart + 1)
            .split('&')
            .filter { it.isNotEmpty() && it.substringBefore('=') != "task" }
    return if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
}

/**
 * Opens the in-app destinations of [raftOwnLinkRoute] that wait for the app shell: a conversation
 * link goes to [messageInbox] (the shell resolves and opens it as an external link, over whatever is
 * shown), an external channel invite to [inviteInbox]. True when it was taken; false for anything
 * else (an Artifact and a join link have their own openers, a web page and an outside link are the
 * link setting's).
 */
internal fun raftOwnLinkShellOpener(
    webUrl: () -> String?,
    appHosts: () -> Set<String> = { RaftClientConfigAppHosts.current },
    messageInbox: RaftMessageLinkInbox = RaftMessageLinkInbox.Process,
    inviteInbox: RaftExternalInviteLinkInbox = RaftExternalInviteLinkInbox.Process,
    sendPromptInbox: RaftSendPromptLinkInbox = RaftSendPromptLinkInbox.Process,
    dataExportInbox: RaftDataExportLinkInbox = RaftDataExportLinkInbox.Process,
    agentDmInbox: RaftAgentDmLinkInbox = RaftAgentDmLinkInbox.Process,
    setupDialogInbox: RaftSetupDialogLinkInbox = RaftSetupDialogLinkInbox.Process,
    serverPickerInbox: RaftServerPickerLinkInbox = RaftServerPickerLinkInbox.Process,
    log: (String) -> Unit = {},
): (String) -> Boolean = { url ->
    when (val route = raftOwnLinkRoute(url, webUrl(), appHosts())) {
        is RaftOwnLinkRoute.Conversation -> {
            val pending = messageInbox.submit(route.link, "message_link_tap")
            log(
                "raft_link_tap route=conversation id=${pending.id} kind=${route.link.routeKind.name} " +
                    "thread=${route.link.isThread} task=${route.link.isTask} msg=${route.link.messageId != null}"
            )
            true
        }
        is RaftOwnLinkRoute.ExternalInvite -> {
            val pending = inviteInbox.submit(route.token, "message_link_tap")
            log("raft_link_tap route=external_invite id=${pending.id}")
            true
        }
        is RaftOwnLinkRoute.SendPrompt -> {
            val pending = sendPromptInbox.submit(route.link, "message_link_tap")
            log("raft_link_tap route=send_prompt id=${pending.id}")
            true
        }
        is RaftOwnLinkRoute.DataExport -> {
            val pending = dataExportInbox.submit(route.link, "message_link_tap")
            log("raft_link_tap route=data_export id=${pending.id} hasServer=${route.link.serverId != null}")
            true
        }
        is RaftOwnLinkRoute.AgentDm -> {
            val pending = agentDmInbox.submit(route.link, "message_link_tap")
            log("raft_link_tap route=agent_dm id=${pending.id} draftPreset=${route.link.draftPreset?.key ?: "none"}")
            true
        }
        is RaftOwnLinkRoute.SetupDialog -> {
            val replaced = setupDialogInbox.pending.value?.id
            val pending = setupDialogInbox.submit(route.link, "message_link_tap")
            log(
                "raft_link_tap route=setup_dialog id=${pending.id} dialog=${route.link.dialog.param} " +
                    "replaced=${replaced ?: "none"}"
            )
            true
        }
        RaftOwnLinkRoute.ServerPicker -> {
            val replaced = serverPickerInbox.pending.value?.id
            val pending = serverPickerInbox.submit("message_link_tap")
            log("raft_link_tap route=server_picker id=${pending.id} replaced=${replaced ?: "none"}")
            true
        }
        else -> false
    }
}

/**
 * Whether [url] is a Raft page the app opens as its web page ([RaftOwnLinkRoute.WebPage]): opened
 * with [RaftLinkOpenIntent.RaftWebPage], so "Default browser" reaches a real browser instead of
 * bouncing off Raft's own App Link / Universal Link.
 */
internal fun raftOwnLinkIsWebPage(url: String, webUrl: String?, appHosts: Set<String> = RaftClientConfigAppHosts.current): Boolean =
    raftOwnLinkRoute(url, webUrl, appHosts) is RaftOwnLinkRoute.WebPage

/**
 * Whether [url] is a link intent the app opens natively on top of whatever is shown: a send-prompt
 * sheet, an agent DM (with its draft preset), a setup dialog or the server picker (`/servers`). An embedded Raft web page
 * ([build.raft.app.settings.SettingsOwnWebViewPage]) hands these to the app instead of following
 * them itself, on every platform (the 2026 recap's short-version buttons, `botiverse/slock#19569`).
 */
internal fun raftOwnLinkIsNativeIntent(url: String, webUrl: String?, appHosts: Set<String> = RaftClientConfigAppHosts.current): Boolean =
    when (raftOwnLinkRoute(url, webUrl, appHosts)) {
        is RaftOwnLinkRoute.SendPrompt,
        is RaftOwnLinkRoute.AgentDm,
        is RaftOwnLinkRoute.SetupDialog,
        RaftOwnLinkRoute.ServerPicker -> true
        else -> false
    }
