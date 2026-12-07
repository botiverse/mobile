package build.raft.app.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import build.raft.app.RAFT_SEARCH_SHORTCUT_EVENT
import build.raft.app.RaftAdaptivePaneState
import build.raft.app.RaftSearchTabHandoffRole
import build.raft.app.RaftSearchTabQueryRequest
import build.raft.app.RaftTimestampDisplayScope
import build.raft.app.compat.pager.Page
import build.raft.app.compat.json.JSONObject
import build.raft.app.data.RaftRatingPrompt
import build.raft.app.get
import build.raft.app.optString
import build.raft.app.reduceRaftAdaptivePane
import build.raft.app.retainedRaftTimestampDisplayState
import build.raft.app.settings.RAFT_APP_SHELL_HOST_DID_APPEAR_PAGER_EVENT
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.settings.RaftAppShellContent

@Page(RAFT_APP_SHELL_PAGE, supportInLocal = true)
internal class ComposeRaftAppShellPage : build.raft.app.base.BasePager() {
    private var initialAuthRestoreTick by mutableStateOf(0)
    private var adaptivePane by mutableStateOf(RaftAdaptivePaneState())
    private var hostDidAppearTick by mutableStateOf(0)
    private var wideHistoryRequest by mutableStateOf<RaftWideNavRequest?>(null)
    private var searchHandoff by mutableStateOf<RaftSearchTabQueryRequest?>(null)
    private var searchShortcutTick by mutableStateOf(0)

    override val raftSearchTabHandoffRole: RaftSearchTabHandoffRole
        get() = RaftSearchTabHandoffRole.Shell

    override val raftOwnsDatabaseLaunch: Boolean
        get() = true

    override fun onRaftSearchTabHandoff(request: RaftSearchTabQueryRequest) {
        searchHandoff = request
    }

    override fun willInit() {
        super.willInit()
        setContent {
            val timestampDisplayState = retainedRaftTimestampDisplayState(pagerId)
            RaftTimestampDisplayScope(timestampDisplayState) {
                RaftAppShellContent(
                    pageVisibleTick = raftPageVisibleResumeTick,
                    initialAuthRestoreTick = initialAuthRestoreTick,
                    pageVisible = raftPageVisible,
                    adaptivePane = adaptivePane,
                    hostDidAppearTick = hostDidAppearTick,
                    wideHistoryRequest = wideHistoryRequest,
                    searchHandoff = searchHandoff,
                    onSearchHandoffApplied = { searchHandoff = null },
                    searchShortcutTick = searchShortcutTick,
                )
            }
        }
    }

    override fun onRaftPageDidAppear(isInitialAppearance: Boolean) {
        if (isInitialAppearance) {
            initialAuthRestoreTick += 1
        } else {
            // Back on the shell (its tasks list) from a pushed page: a finished task opened from
            // the list may ask for a store rating now (RaftRatingPrompt, task_result_viewed).
            RaftRatingPrompt.onTaskListShown()
        }
    }

    override fun onRaftAdaptivePaneChanged(eventData: JSONObject) {
        val event = eventData.toRaftAdaptivePaneEventOrNull() ?: return
        adaptivePane = reduceRaftAdaptivePane(adaptivePane, event)
    }

    override fun onReceivePagerEvent(pagerEvent: String, eventData: JSONObject) {
        super.onReceivePagerEvent(pagerEvent, eventData)
        if (pagerEvent == RAFT_APP_SHELL_HOST_DID_APPEAR_PAGER_EVENT) {
            hostDidAppearTick =
                handleRaftAppShellHostDidAppear(
                    previousHostDidAppearTick = hostDidAppearTick,
                    onTaskListShown = RaftRatingPrompt::onTaskListShown,
                )
        }
        if (pagerEvent == RAFT_SEARCH_SHORTCUT_EVENT) {
            searchShortcutTick += 1
        }
        if (pagerEvent == RAFT_WIDE_HISTORY_NAVIGATE_EVENT) {
            val direction = RaftWideNavDirection.fromWireName(eventData.optString(RAFT_WIDE_HISTORY_DIRECTION)) ?: return
            wideHistoryRequest = RaftWideNavRequest(direction, nonce = (wideHistoryRequest?.nonce ?: 0) + 1)
        }
    }
}

/**
 * iOS native pop back to the shell sends `RAFT_APP_SHELL_HOST_DID_APPEAR_PAGER_EVENT` directly
 * because Compose `pageDidAppear` does not reliably follow UIKit pop. Ignore the initial shell
 * appearance (`previousHostDidAppearTick == 0`) and notify [onTaskListShown] on reappearances;
 * `RaftRatingPrompt.onTaskListShown()` atomically consumes `openedTask`, so firing from both
 * `onRaftPageDidAppear(false)` and the host event is idempotent.
 */
internal fun handleRaftAppShellHostDidAppear(
    previousHostDidAppearTick: Int,
    onTaskListShown: () -> Unit,
): Int {
    if (previousHostDidAppearTick > 0) {
        onTaskListShown()
    }
    return previousHostDidAppearTick + 1
}
