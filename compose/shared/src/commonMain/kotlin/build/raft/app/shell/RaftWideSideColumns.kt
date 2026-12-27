package build.raft.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import build.raft.app.RaftAdaptiveDetailIdentity
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.cmp.host.LocalRaftHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.nav.RaftBackArbiterAction
import build.raft.app.nav.RaftBackArbiterState
import build.raft.app.nav.raftArbitrateWideBack
import build.raft.designsystem.components.RaftPaneGridExpand
import kotlinx.serialization.json.JsonObject

/*
 * The shell's side columns on the wide layout (RaftWidePanes.kt; #189 steps 3 and 4), kept out of SettingsHomePage's
 * RaftAppShellReadyContent, whose method is at the JVM's 64 KB limit: the pages the conversation opened in the profile
 * column (a member's profile over the channel details) and the Artifact it opened in the Artifact column. Both belong
 * to that conversation (web: its page's address), not to what its detail shows: jumping to a message, and a reply
 * thread replacing the conversation in the detail, folding into it or going back to it, keep them; picking another
 * conversation closes them, and its beside memory (AppShellBesideMemoryEffects.kt) opens what was open beside that
 * one. When the window leaves the wide layout they reopen as pages on the platform stack, as they would have opened
 * there.
 */

/**
 * The conversation a detail belongs to, by server and id: a channel's or a DM's own, a reply thread's parent (its
 * thread is a pane of that conversation, as the side thread is). The side columns are this conversation's.
 */
internal data class RaftDetailConversation(val serverId: String, val conversationId: String)

internal fun RaftAdaptiveDetailIdentity.detailConversation(): RaftDetailConversation =
    RaftDetailConversation(serverId, parentChannelId?.takeIf { surfaceKind == RaftThreadSurfaceKind.ReplyThread } ?: threadId)

/** The tab an agent's profile in the profile column shows ([tab], `profile`, `activity`, …), by the page's entry id. */
internal data class RaftProfileAgentTab(val entryId: Long, val tab: String)

/**
 * The side columns' pages, whether each column is on screen right now (Back goes by that, not the pages alone), and
 * the row's Expand (#189 rule 5, [expand]; it replaced the thread's Focus mode).
 */
@Stable
internal class RaftWideSideColumns {
    var profile by mutableStateOf(RaftProfileColumnPanes())
    var profileShown by mutableStateOf(false)
    var artifact by mutableStateOf(RaftArtifactColumnPane())
    var artifactShown by mutableStateOf(false)
    val expand = RaftPaneGridExpand()
    val artifactFullscreen = RaftArtifactFullscreenState()

    /** The conversation the columns' pages belong to ([moveTo]); null before any. */
    var conversation by mutableStateOf<RaftDetailConversation?>(null)
        private set

    /** The tab the agent profile at the top of the profile cell shows, as its page reports it ([reportAgentTab]). */
    var profileAgentTab by mutableStateOf<RaftProfileAgentTab?>(null)
        private set

    /** Another conversation was picked: its columns close and the row is restored. */
    fun cleared() {
        profile = profile.cleared()
        artifact = artifact.cleared()
        profileAgentTab = null
        expand.restore()
        artifactFullscreen.exit()
    }

    /** [next] is the conversation now: the columns close for it ([cleared]) and are its from now on. */
    fun moveTo(next: RaftDetailConversation?) {
        cleared()
        conversation = next
    }

    /** The agent profile page of entry [entryId] in the profile cell shows [tab] (MembersDetailContent reports it). */
    fun reportAgentTab(entryId: Long, tab: String) {
        val next = RaftProfileAgentTab(entryId, tab)
        if (profileAgentTab != next) profileAgentTab = next
    }

    /**
     * The window left the wide layout: every page reopens on [navigator] in Back's order, the one opened last on top:
     * the profile pages open before the Artifact, the Artifact, then those opened after it.
     */
    fun reopenOn(navigator: RaftCmpNavigator) {
        val artifactEntry = artifact.entry
        val keys = profile.pagesWithKeys
        if (artifactEntry != null) keys.filter { it.first in artifact.below }.forEach { navigator.openPage(it.second.pageName, it.second.pageData) }
        if (artifactEntry != null) navigator.openPage(artifactEntry.pageName, artifactEntry.pageData)
        keys.filter { artifactEntry == null || it.first !in artifact.below }.forEach { navigator.openPage(it.second.pageName, it.second.pageData) }
        cleared()
    }

    /**
     * The shell's history Back (Cmd+[, the top bar) on the wide layout, governed by
     * [raftArbitrateWideBack]: exits Artifact fullscreen first, then restores an expanded row, else
     * closes the visible supporting column opened last, and returns true; else false (the history
     * steps). [overlayOpen]: the Tasks page's task column.
     */
    fun back(overlayOpen: Boolean, source: String, log: (String) -> Unit): Boolean {
        val action =
            raftArbitrateWideBack(
                RaftBackArbiterState(
                    active = true,
                    overlayOpen = overlayOpen,
                    artifactFullscreenActive = artifactFullscreen.isActive,
                    rowExpanded = expand.region != null,
                    profile = profile,
                    profileShown = profileShown,
                    artifact = artifact,
                    artifactShown = artifactShown,
                ),
            )
        return when (action) {
            RaftBackArbiterAction.ExitArtifactFullscreen -> {
                artifactFullscreen.exit()
                log("wide_history_back source=$source pops=${action.diagnosticsName}")
                true
            }
            RaftBackArbiterAction.RestoreRowExpand -> {
                expand.restore()
                log("wide_history_back source=$source pops=${action.diagnosticsName}")
                true
            }
            RaftBackArbiterAction.PopArtifactColumn -> {
                log("wide_history_back source=$source pops=${action.diagnosticsName}")
                artifact = artifact.cleared()
                true
            }
            RaftBackArbiterAction.PopProfileColumn -> {
                log("wide_history_back source=$source pops=${action.diagnosticsName} cell=${profile.backCell?.id}")
                profile = profile.back()
                true
            }
            RaftBackArbiterAction.PopDetailSubStack,
            RaftBackArbiterAction.Existing -> false
        }
    }
}

/**
 * The shell's [RaftWideSideColumns], cleared when the conversation of [selection] (the detail picked,
 * [detailConversation]) changes, not when the detail alone does, and reopened on the platform stack when
 * [navRailActive] goes off, in that order. Leaving [tab] restores an expanded row: Cmd+[ on another tab must not
 * restore a row nobody sees (PR #4678 review).
 */
@Composable
internal fun rememberRaftWideSideColumns(
    selection: RaftAdaptiveDetailIdentity?,
    navRailActive: Boolean,
    tab: Any? = null,
): RaftWideSideColumns {
    val columns = remember { RaftWideSideColumns() }
    val navigator = LocalRaftHost.current.navigator
    val conversation = selection?.detailConversation()
    LaunchedEffect(conversation) { columns.moveTo(conversation) }
    LaunchedEffect(tab) {
        columns.expand.restore()
        columns.artifactFullscreen.exit()
    }
    LaunchedEffect(navRailActive) { if (!navRailActive) columns.reopenOn(navigator) }
    return columns
}

/**
 * SettingsHomePage's [RaftWorkspaceDetailGrid] over the shell's [columns]: [columnHost] is where the columns may stand
 * (the wide layout with room for a side column; it also reports whether they are shown), [detailAccepted] whether the
 * pane shows the selection. [openDetail]: a conversation opened from the profile column (the profile's Message); true
 * when it opened.
 */
@Composable
internal fun RaftWorkspaceDetailRow(
    modifier: Modifier,
    columns: RaftWideSideColumns,
    columnHost: Boolean,
    detailAccepted: Boolean,
    tabSelected: Boolean,
    active: Boolean,
    sideThreadColumn: RaftPaneGridColumn?,
    openDetail: (JsonObject) -> Boolean,
    main: @Composable () -> Unit,
) {
    RaftWorkspaceDetailGrid(
        modifier = modifier,
        wide = columnHost,
        panes = { columns.profile },
        onPanesChange = { columns.profile = it },
        columnOpen = columnHost && detailAccepted && columns.profile.isOpen,
        tabSelected = tabSelected,
        active = active,
        sideThreadColumn = sideThreadColumn,
        // Only the main detail pane reports whether the columns are shown.
        reportHost = columnHost,
        onShown = { columns.profileShown = it },
        openDetail = { _, pageData -> openDetail(pageData) },
        // The Artifact column (#189 step 4): an Artifact opened here shows beside the conversation.
        artifact = { columns.artifact },
        onArtifactChange = { columns.artifact = it },
        artifactOpen = columnHost && detailAccepted && columns.artifact.isOpen,
        onArtifactShown = { columns.artifactShown = it },
        expand = columns.expand,
        onAgentTab = columns::reportAgentTab,
        main = main,
    )
}
