package build.raft.app.agents

import build.raft.app.data.RaftClientConfigAppHosts
import build.raft.app.data.SharedAuthResult
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.thread.RaftMessageLinkInbox
import build.raft.app.thread.isRaftLinkIdentifier
import build.raft.app.thread.raftLinkPercentDecodeOrNull
import build.raft.app.thread.raftOwnWebLinkPath
import build.raft.app.thread.raftOwnWebLinkRawQueryOrNull
import kotlin.time.Clock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val SETUP_DIALOG_LINK_PARAM: String = "dialog"

/** The setup dialogs a `?dialog=` link opens (web `SetupDialogLinkIntent.tsx`, `botiverse/slock#19569`). */
internal enum class RaftSetupDialog(val param: String) {
    /** `?dialog=add-computer`: Add Computer (web needs `registerMachines`). */
    AddComputer("add-computer"),

    /** `?dialog=create-agent`: Create Agent (web needs `createAgents`). */
    CreateAgent("create-agent"),
    ;

    companion object {
        fun fromParam(raw: String?): RaftSetupDialog? = entries.firstOrNull { it.param == raw }
    }
}

/**
 * A parsed setup-dialog link: `/s/<slug>[/<anything>]?dialog=add-computer|create-agent` on one of
 * Raft's own web origins. The 2026 recap's short version links `/s/<slug>/computers?dialog=…`.
 */
internal data class RaftSetupDialogLink(
    val serverSlug: String,
    val dialog: RaftSetupDialog,
)

/**
 * Parses a setup-dialog link, or null when [url] is not one:
 * - The first `dialog` query parameter (percent-decoded) is exactly `add-computer` or `create-agent`.
 * - The path is `/s/<slug>` or below it; [isRaftLinkIdentifier] validates `<slug>`. Web also acts
 *   on a path outside `/s/` (on the current server); the app takes only links that name a server.
 * - Never throws on blank, control-character, backslash or invalid-percent URLs.
 */
internal fun parseRaftSetupDialogLink(
    url: String,
    configuredWebUrl: String? = null,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): RaftSetupDialogLink? {
    val raw = url.trim()
    if (raw.isEmpty() || raw.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f } || '\\' in raw) {
        return null
    }
    val ownPath = raftOwnWebLinkPath(raw, configuredWebUrl, appHosts) ?: return null
    val rawQuery = raftOwnWebLinkRawQueryOrNull(raw, configuredWebUrl, appHosts) ?: return null
    if (rawQuery.isEmpty()) return null
    var dialogValue: String? = null
    for (part in rawQuery.split('&')) {
        if (part.isEmpty()) continue
        val key = raftLinkPercentDecodeOrNull(part.substringBefore('=')) ?: return null
        if (key != SETUP_DIALOG_LINK_PARAM) continue
        dialogValue = raftLinkPercentDecodeOrNull(part.substringAfter('=', missingDelimiterValue = "")) ?: return null
        break
    }
    val dialog = RaftSetupDialog.fromParam(dialogValue) ?: return null

    val path = ownPath.path
    if (!path.startsWith("/s/")) return null
    val slugSegment = path.removePrefix("/s/").substringBefore('/')
    if ('%' in slugSegment) return null
    val slug = slugSegment.takeIf(::isRaftLinkIdentifier) ?: return null
    return RaftSetupDialogLink(serverSlug = slug, dialog = dialog)
}

/** A setup-dialog link waiting for a ready app shell, as [RaftPendingAgentDmLink] waits. */
internal data class RaftPendingSetupDialogLink(
    val id: Long,
    val link: RaftSetupDialogLink,
    val receivedAtEpochMillis: Long,
    val source: String,
)

/**
 * The process-wide single slot for a setup-dialog link ([parseRaftSetupDialogLink]), tapped in the
 * app or opened from outside it: newest wins, taken once by a shell with a ready session, dropped
 * after [ttlMillis].
 */
internal class RaftSetupDialogLinkInbox(
    private val nowEpochMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val ttlMillis: Long = RaftMessageLinkInbox.DefaultTtlMillis,
) {
    private val lock = SynchronizedObject()
    private var nextId = 1L
    private val mutablePending = MutableStateFlow<RaftPendingSetupDialogLink?>(null)
    val pending: StateFlow<RaftPendingSetupDialogLink?> = mutablePending.asStateFlow()

    fun submit(link: RaftSetupDialogLink, source: String): RaftPendingSetupDialogLink = synchronized(lock) {
        RaftPendingSetupDialogLink(
            id = nextId++,
            link = link,
            receivedAtEpochMillis = nowEpochMillis(),
            source = source,
        ).also { mutablePending.value = it }
    }

    /** Takes the pending link [id]; null when already taken, replaced, or expired (then cleared). */
    fun take(id: Long): RaftPendingSetupDialogLink? = synchronized(lock) {
        val current = mutablePending.value?.takeIf { it.id == id } ?: return null
        mutablePending.value = null
        current.takeIf { nowEpochMillis() - it.receivedAtEpochMillis <= ttlMillis }
    }

    fun clear() = synchronized(lock) { mutablePending.value = null }

    companion object {
        /** The slot platform ingresses, link taps, and every app shell share. */
        val Process: RaftSetupDialogLinkInbox = RaftSetupDialogLinkInbox()
    }
}

/**
 * Whether the viewer may open [dialog] on [server] (web `SetupDialogLinkIntent.tsx`, slock #20326):
 * owners and admins always qualify by role; non-guest members qualify when the server's machine list
 * answers `canAddComputer` / `canCreateAgents` (verified on the Computers page once loaded). Guests
 * may never add a Computer or create an agent.
 */
internal fun canOpenSetupDialogFromLink(server: StoredAuthServer, dialog: RaftSetupDialog): Boolean =
    when (dialog) {
        RaftSetupDialog.AddComputer,
        RaftSetupDialog.CreateAgent -> {
            val summary = server.toServerSummary()
            summary.permissions.canManageSettings || !summary.role.equals("guest", ignoreCase = true)
        }
    }

/** Shell hooks needed by [executeRaftSetupDialogLink]. */
internal interface RaftSetupDialogLinkExecutionHost {
    fun currentSession(): StoredAuthSession?

    fun currentSelectedServerId(): String?

    suspend fun selectServer(targetServerId: String): SharedAuthResult<StoredAuthSession>

    fun onServerSwitched(updatedSession: StoredAuthSession, targetServerId: String)

    fun onServerSwitchFailed(result: SharedAuthResult.Failure, targetServerId: String)

    fun onUnauthenticated(targetServerId: String)

    fun onDismissServerMenu()

    fun openServerNotFound()

    /**
     * Opens the server's Computers page (where the recap's links point, `/s/<slug>/computers`),
     * with [dialog] opened on it once it has loaded; null opens the page alone.
     */
    fun openComputers(targetServerId: String, dialog: RaftSetupDialog?, switchedServer: Boolean)

    fun log(message: String)
}

/**
 * Opens a taken [RaftPendingSetupDialogLink] in the ready shell (web `SetupDialogLinkIntent.tsx`):
 * 1. Matches `link.serverSlug` (case-insensitive) against the account's servers; the neutral
 *    link-not-found page when the account is not in that server.
 * 2. Switches to that server first when needed.
 * 3. Opens its Computers page with the dialog, or, for a viewer without the capability
 *    ([canOpenSetupDialogFromLink]), the page alone: web stays on the linked page and opens nothing.
 */
internal suspend fun executeRaftSetupDialogLink(
    taken: RaftPendingSetupDialogLink,
    host: RaftSetupDialogLinkExecutionHost,
) {
    val session = host.currentSession()
    if (session == null) {
        host.log("setup_dialog_link_skip reason=no_ready_session id=${taken.id} source=${taken.source}")
        return
    }
    val targetServer =
        session.servers.firstOrNull { server ->
            val serverSlug = server.slug
            serverSlug != null && serverSlug.equals(taken.link.serverSlug, ignoreCase = true)
        }
    if (targetServer == null) {
        host.log(
            "setup_dialog_link_open result=server_not_found id=${taken.id} " +
                "dialog=${taken.link.dialog.param} source=${taken.source}"
        )
        host.openServerNotFound()
        return
    }
    val targetServerId = targetServer.id
    val initialServerId =
        host.currentSelectedServerId()?.trim()?.takeIf(String::isNotBlank)
            ?: session.currentServerId
    var switchedServer = false
    if (initialServerId != targetServerId) {
        when (val switchResult = host.selectServer(targetServerId)) {
            is SharedAuthResult.Success -> {
                switchedServer = true
                host.onServerSwitched(switchResult.data, targetServerId)
            }
            is SharedAuthResult.Failure -> {
                host.onServerSwitchFailed(switchResult, targetServerId)
                return
            }
            SharedAuthResult.Unauthenticated -> {
                host.onUnauthenticated(targetServerId)
                return
            }
        }
    }
    host.onDismissServerMenu()
    val allowed = canOpenSetupDialogFromLink(targetServer, taken.link.dialog)
    host.openComputers(
        targetServerId = targetServerId,
        dialog = taken.link.dialog.takeIf { allowed },
        switchedServer = switchedServer,
    )
    host.log(
        "setup_dialog_link_open result=${if (allowed) "dialog" else "page_only"} id=${taken.id} " +
            "dialog=${taken.link.dialog.param} source=${taken.source} targetServerId=$targetServerId " +
            "switchedServer=$switchedServer"
    )
}

/**
 * Switches to the account's server named [serverSlug] (case-insensitive) the way
 * [executeRaftSetupDialogLink] does, for a link that needs that server's Home while the current
 * server's setup blocks it ([build.raft.app.shell.RaftSetupBlockedShellNavigationIntakeHost]).
 * Returns the outcome for the log: `switched`, `same_server`, `server_not_found`,
 * `no_ready_session`, `failed` or `unauthenticated`.
 */
internal suspend fun switchToRaftLinkServer(serverSlug: String, host: RaftSetupDialogLinkExecutionHost): String {
    val session = host.currentSession() ?: return "no_ready_session"
    val targetServer =
        session.servers.firstOrNull { server -> server.slug?.equals(serverSlug, ignoreCase = true) == true }
            ?: return "server_not_found"
    val targetServerId = targetServer.id
    val currentServerId = host.currentSelectedServerId()?.trim()?.takeIf(String::isNotBlank) ?: session.currentServerId
    if (currentServerId == targetServerId) return "same_server"
    return when (val switchResult = host.selectServer(targetServerId)) {
        is SharedAuthResult.Success -> {
            host.onServerSwitched(switchResult.data, targetServerId)
            "switched"
        }
        is SharedAuthResult.Failure -> {
            host.onServerSwitchFailed(switchResult, targetServerId)
            "failed"
        }
        SharedAuthResult.Unauthenticated -> {
            host.onUnauthenticated(targetServerId)
            "unauthenticated"
        }
    }
}
