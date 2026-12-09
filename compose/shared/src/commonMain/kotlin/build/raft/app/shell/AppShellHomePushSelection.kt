package build.raft.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import build.raft.app.data.SharedHomeIntent
import build.raft.app.data.SharedHomeShellIntent
import build.raft.app.data.SharedHomeShellStore
import build.raft.app.nav.LocalRaftStackRootCover
import build.raft.app.nav.RaftStackRootCover
import kotlinx.coroutines.CoroutineScope

/**
 * The shell's Home selection for conversations it opens, through an [AppShellPushSelectionHold]
 * (#proj-mobile:#603): what the shell and Home stores receive when a conversation opens, when the
 * push it opened with is undone, and when a server switch or a pop to the shell cancels it.
 *
 * [cover] null: no page stack pushes over this shell, every selection applies at once.
 * [returnSelection]: the shell's selection once it shows again with no pushed conversation over it
 * (null on a phone; a wide layout's detail keeps its list selection), the value the shell's return
 * effect writes when it shows after hiding.
 */
internal class AppShellHomePushSelection(
    scope: CoroutineScope,
    cover: RaftStackRootCover?,
    private val homeShellStore: SharedHomeShellStore,
    currentServerId: () -> String?,
    returnSelection: () -> String?,
    log: (String) -> Unit = {},
) {
    private val hold =
        AppShellPushSelectionHold(
            scope = scope,
            awaitPushSettled = cover?.let { c -> suspend { c.awaitPushSettled() } },
            currentServerId = currentServerId,
            onPushUndone = {
                // The shell is on top again and never hid: write what its return effect would have
                // written after a hide, so nothing stays selected on a visible Home.
                val selection = returnSelection()
                log("app_shell_return_selection selected=${selection.orEmpty()} reason=push_undone")
                homeShellStore.dispatch(SharedHomeShellIntent.SetSelectedConversation(selection))
            },
            log = log,
        )

    /** See [AppShellPushSelectionHold.heldConversationId]. */
    val heldConversationId: String?
        get() = hold.heldConversationId

    /** True while a selection waits for its push to settle. */
    val holding: Boolean
        get() = hold.holding

    /**
     * Home opened [conversationId] on [serverId]; [opensWithPush]: pushed over the shell (selected
     * once that push settled), else beside Home or nowhere (selected at once).
     */
    fun openConversation(conversationId: String, serverId: String?, opensWithPush: Boolean) {
        hold.select(opensWithPush = opensWithPush, conversationId = conversationId, serverId = serverId) {
            homeShellStore.dispatch(SharedHomeShellIntent.SetSelectedConversation(conversationId))
        }
    }

    /**
     * A Home list intent: a row's [SharedHomeIntent.SelectConversation] for the conversation just
     * opened waits with that open's push; anything else (and a selection with nothing held) goes to
     * the store at once.
     */
    fun dispatchHomeIntent(intent: SharedHomeIntent) {
        val held =
            intent is SharedHomeIntent.SelectConversation &&
                hold.holdWithPush { homeShellStore.dispatch(SharedHomeShellIntent.Home(intent)) }
        if (!held) homeShellStore.dispatch(SharedHomeShellIntent.Home(intent))
    }

    /** Drops a held selection without applying it: a server switch, a pop back to the shell. */
    fun cancel(reason: String) = hold.cancel(reason)
}

/**
 * The shell's [AppShellHomePushSelection], over the page stack's root cover when the shell is the
 * phone page stack's root page ([LocalRaftStackRootCover]). The callbacks are read at call time.
 */
@Composable
internal fun rememberAppShellHomePushSelection(
    scope: CoroutineScope,
    homeShellStore: SharedHomeShellStore,
    currentServerId: () -> String?,
    returnSelection: () -> String?,
    log: (String) -> Unit,
): AppShellHomePushSelection {
    val cover = LocalRaftStackRootCover.current
    val latestCurrentServerId by rememberUpdatedState(currentServerId)
    val latestReturnSelection by rememberUpdatedState(returnSelection)
    val latestLog by rememberUpdatedState(log)
    return remember(scope, cover, homeShellStore) {
        AppShellHomePushSelection(
            scope = scope,
            cover = cover,
            homeShellStore = homeShellStore,
            currentServerId = { latestCurrentServerId() },
            returnSelection = { latestReturnSelection() },
            log = { latestLog(it) },
        )
    }
}

/**
 * The conversation the shell treats as on screen for foreground banners and system notifications:
 * the one whose selection is held while its push slides in, else [composedSelectedConversationId]
 * (the shell's selection as last composed). Read at call time, outside composition.
 */
@Composable
internal fun AppShellHomePushSelection.rememberForegroundVisibleConversationIdState(
    composedSelectedConversationId: String?,
): State<String?> {
    val composed = rememberUpdatedState(composedSelectedConversationId)
    return remember(this, composed) {
        object : State<String?> {
            override val value: String?
                get() = heldConversationId ?: composed.value
        }
    }
}
