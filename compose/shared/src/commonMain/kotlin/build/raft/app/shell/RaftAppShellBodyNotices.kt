package build.raft.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import build.raft.app.data.RaftAppUpdateCoordinator
import build.raft.app.data.RaftAppUpdateCoordinatorState
import build.raft.app.data.SharedHomeNotification
import build.raft.app.data.toSharedHomeAppUpdateNotification
import build.raft.app.settings.toHomeNotificationItem

/** What the shell can say in the body-top slot, most important first. One shows at a time. */
internal enum class RaftAppShellBodyNotice {
    /** The page heads say it themselves (the status in place of the title), so the slot stays empty. */
    Offline,
    AppUpdateReady,
    BackgroundKill,
    AppUpdateAvailable,
}

internal enum class RaftAppShellUpdateStage { None, Available, ReadyToComplete }

/**
 * The one notice of the body-top slot, by how much it matters to using the app now: offline, then an
 * update that only needs installing or a restart, then the background-kill notice, then an ordinary
 * available update. The update is the whole app's state, so it shows on every main tab, but never on
 * a pushed, secondary or detail page ([topLevelPage] false).
 */
internal fun resolveRaftAppShellBodyNotice(
    topLevelPage: Boolean,
    offline: Boolean,
    updateStage: RaftAppShellUpdateStage,
    backgroundKillNotice: Boolean,
): RaftAppShellBodyNotice? =
    RaftAppShellBodyNotice.entries.firstOrNull { notice ->
        when (notice) {
            RaftAppShellBodyNotice.Offline -> offline
            RaftAppShellBodyNotice.AppUpdateReady -> topLevelPage && updateStage == RaftAppShellUpdateStage.ReadyToComplete
            RaftAppShellBodyNotice.BackgroundKill -> backgroundKillNotice
            RaftAppShellBodyNotice.AppUpdateAvailable -> topLevelPage && updateStage == RaftAppShellUpdateStage.Available
        }
    }

/**
 * The update line's content, or null while there is none to show: the same rule as the wide top bar's
 * button (a snoozed ordinary update is hidden, a ready one stays, a blocked build shows none).
 */
internal fun RaftAppUpdateCoordinatorState.ambientUpdateNotification(): SharedHomeNotification? =
    if (decision.showAmbientPrompt) snapshot?.toSharedHomeAppUpdateNotification() else null

/**
 * The shell's body-top slot ([LocalRaftAppShellBodyTopBanner]) for layouts without a top bar. The slot
 * keeps one identity while the shell lives; what it shows is read where a page draws it, so an update's
 * progress recomposes that line and not the shell.
 */
@Composable
internal fun rememberRaftAppShellBodyNoticeSlot(
    networkStatus: RaftAppShellNetworkStatus,
    backgroundKillNotice: (@Composable () -> Unit)?,
    onOpenAppUpdate: (() -> Unit)?,
    coordinator: RaftAppUpdateCoordinator,
): @Composable (topLevelPage: Boolean) -> Unit {
    val currentNetworkStatus by rememberUpdatedState(networkStatus)
    val currentBackgroundKillNotice by rememberUpdatedState(backgroundKillNotice)
    val currentOnOpenAppUpdate by rememberUpdatedState(onOpenAppUpdate)
    return remember<@Composable (Boolean) -> Unit>(coordinator) {
        { topLevelPage ->
            RaftAppShellBodyNotices(
                topLevelPage = topLevelPage,
                offline = currentNetworkStatus == RaftAppShellNetworkStatus.Offline,
                backgroundKillNotice = currentBackgroundKillNotice,
                onOpenAppUpdate = currentOnOpenAppUpdate,
                coordinator = coordinator,
            )
        }
    }
}

@Composable
private fun RaftAppShellBodyNotices(
    topLevelPage: Boolean,
    offline: Boolean,
    backgroundKillNotice: (@Composable () -> Unit)?,
    onOpenAppUpdate: (() -> Unit)?,
    coordinator: RaftAppUpdateCoordinator,
) {
    val updateState by coordinator.state.collectAsState()
    val update = if (onOpenAppUpdate != null) updateState.ambientUpdateNotification() else null
    val notice =
        resolveRaftAppShellBodyNotice(
            topLevelPage = topLevelPage,
            offline = offline,
            updateStage =
                when {
                    update == null -> RaftAppShellUpdateStage.None
                    updateState.decision.isReadyToComplete -> RaftAppShellUpdateStage.ReadyToComplete
                    else -> RaftAppShellUpdateStage.Available
                },
            backgroundKillNotice = backgroundKillNotice != null,
        )
    when (notice) {
        RaftAppShellBodyNotice.AppUpdateReady,
        RaftAppShellBodyNotice.AppUpdateAvailable ->
            if (update != null && onOpenAppUpdate != null) {
                RaftAppUpdateBanner(notification = update.toHomeNotificationItem(), onClick = onOpenAppUpdate)
            }
        RaftAppShellBodyNotice.BackgroundKill -> backgroundKillNotice?.invoke()
        RaftAppShellBodyNotice.Offline,
        null -> Unit
    }
}
