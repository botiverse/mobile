package build.raft.app.shell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.RaftAdaptivePaneLayout
import build.raft.app.RaftAdaptivePaneState
import build.raft.app.RaftMainTabHeaderTitleStyle
import build.raft.app.RaftTopPageHeader
import build.raft.app.settings.appShellPhoneBottomTabs

internal const val AppShellRestoreFrameTestTag = "app_shell_restore_frame"
internal const val AppShellRestoreFrameSkeletonTestTag = "app_shell_restore_frame_skeleton"

/**
 * The title of the restore frame's head for the tab the window opens on: the tab bar's label of
 * that tab (Chat for Home).
 */
internal fun appShellRestoreFrameTitle(selectedTab: String, labels: Map<String, String>): String {
    val destination =
        when (appShellPhoneBottomBarSelectedKey(selectedTab)) {
            "activity" -> RaftAppDestination.Activity
            "tasks" -> RaftAppDestination.Tasks
            AppShellSearchTabKey -> RaftAppDestination.Search
            "more" -> RaftAppDestination.Server
            else -> RaftAppDestination.Chat
        }
    return labels[destination.id].orEmpty()
}

/**
 * What a server switch's new window (Multiple app windows, `suppressRestoreLanding`) shows while
 * it reads the stored session: the shell itself, its head with the tab's name and the tab bar on
 * the clean app canvas, without flashing list skeleton bars during the few transition frames until
 * the shell is ready. Nothing here acts on a tap (the tab bar's taps go nowhere).
 */
@Composable
internal fun AppShellNewWindowRestoreFrame(
    adaptivePane: RaftAdaptivePaneState,
    selectedTab: String,
) {
    val shellScope = rememberRaftAppShellScope(adaptivePane)
    val labels = raftNavLabels(RaftNavPresentation.PhoneBar)
    val phoneBar = adaptivePane.layout != RaftAdaptivePaneLayout.DualPane
    val bottomTabs =
        appShellPhoneBottomTabs(
            selectedTab = selectedTab,
            homeLabel = labels[RaftAppDestination.Chat.id].orEmpty(),
            activityLabel = labels[RaftAppDestination.Activity.id].orEmpty(),
            searchLabel = labels[RaftAppDestination.Search.id].orEmpty(),
            tasksLabel = labels[RaftAppDestination.Tasks.id].orEmpty(),
            moreLabel = labels[RaftAppDestination.Server.id].orEmpty(),
        )
    RaftAppShellSurface(
        shellScope = shellScope,
        bottomTabs = bottomTabs,
        onBottomTabSelected = {},
        modifier = Modifier.testTag(AppShellRestoreFrameTestTag),
        showBottomTabs = phoneBar,
        interactionLocked = false,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            RaftTopPageHeader(
                title = appShellRestoreFrameTitle(selectedTab, labels),
                topSafeAreaOverride = shellScope.topSafeArea,
                contentStartPadding = 16.dp,
                titleStyle = RaftMainTabHeaderTitleStyle,
                showBodyTopBanner = false,
            )
        }
    }
}
