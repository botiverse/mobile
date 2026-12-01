package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import build.raft.app.data.FakeInboxRepository
import build.raft.app.data.InboxFilter
import build.raft.app.data.SharedActivityIntent
import build.raft.app.data.activityItem
import build.raft.app.data.activityStore
import build.raft.app.data.snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * mobile #499 (artin): Activity › Unread, open a row, Back. On a phone the conversation is pushed over
 * the Activity tab (the list is not active while it shows), yet Back must find the opened row still
 * listed, shown read, though the server no longer lists it (web `activityVisit`). Leaving the tab
 * ends the visit: the next entry lists only what is unread. Drives the panel's own effects
 * ([ActivitySurfaceVisitEffects]) against a real [build.raft.app.data.SharedActivityStore].
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class ActivityUnreadOpenBackUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun openThenBackKeepsTheRowShownReadUntilTheTabIsLeft() {
        val rowA = activityItem("channel-a", unreadCount = 2)
        val rowB = activityItem("channel-b", unreadCount = 1)
        // The server stops listing A once it is read.
        val inbox = FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(rowA, rowB)), snapshot(listOf(rowB))))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            // The store's clock: each entry comes long after the last load, so its refresh never
            // joins one still in flight (ActivityRefreshCoalesceWindowMillis).
            var now = 0L
            val logs = java.util.Collections.synchronizedList(mutableListOf<String>())
            val store = activityStore(scope, inbox, nowMillis = { now }, diagnosticsLogger = { logs += it })
            fun ComposeUiTest.awaitLoads(count: Int) {
                try {
                    waitUntil(timeoutMillis = 5_000) { inbox.initialLoadCount >= count }
                } catch (e: ComposeTimeoutException) {
                    throw AssertionError(
                        "expected $count loads, saw ${inbox.initialLoadCount}; items=" +
                            store.state.value.items.map { it.key to it.unreadCount } +
                            " retained=${store.state.value.retainedReadRowKeys}\n" + logs.takeLast(60).joinToString("\n"),
                        e
                    )
                }
            }
            store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
            // The shell's two inputs: the list shown (the tab placed, nothing pushed over it), and the
            // Activity tab still the selected one (the visit).
            var active by mutableStateOf(true)
            var visitActive by mutableStateOf(true)
            fun tag(key: String, read: Boolean) = "row:$key:${if (read) "read" else "unread"}"
            runRobolectricComposeUiTest {
                setContent {
                    ActivitySurfaceVisitEffects(store, active = active, visitActive = visitActive)
                    val state by store.state.collectAsState()
                    if (active) {
                        Column {
                            state.items.forEach { item ->
                                Text(item.key, Modifier.testTag(tag(item.key, read = item.unreadCount <= 0)))
                            }
                        }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag(tag(rowA.key, read = false))).fetchSemanticsNodes().isNotEmpty() }

                // Tap A (SharedInboxPanel's open: read it, retain it); its conversation is pushed over the tab.
                runOnIdle {
                    store.dispatch(SharedActivityIntent.MarkRead(rowA))
                    store.dispatch(SharedActivityIntent.RowOpened(rowA))
                    active = false
                }
                waitForIdle()

                // Back: the tab shows again and refreshes from the server, which no longer lists A.
                runOnIdle {
                    now += 60_000L
                    active = true
                }
                awaitLoads(2)
                waitForIdle()
                onNodeWithTag(tag(rowA.key, read = true)).assertExists()
                onNodeWithTag(tag(rowB.key, read = false)).assertExists()

                // Leave Activity for another tab, then come back: the visit ended, A is gone.
                runOnIdle {
                    active = false
                    visitActive = false
                }
                waitForIdle()
                runOnIdle {
                    now += 60_000L
                    visitActive = true
                    active = true
                }
                awaitLoads(3)
                waitForIdle()
                onNodeWithTag(tag(rowA.key, read = true)).assertDoesNotExist()
                onNodeWithTag(tag(rowB.key, read = false)).assertExists()
            }
        } finally {
            scope.cancel()
        }
    }
}
