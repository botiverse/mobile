package build.raft.app.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.data.SharedActivityIntent
import build.raft.app.data.SharedActivityState
import build.raft.app.data.SharedHomeIntent
import build.raft.app.data.SharedHomeSearchSavedIntent
import build.raft.app.data.SharedHomeSearchSavedState
import build.raft.app.data.SharedHomeShellIntent
import build.raft.app.data.SharedHomeShellStore
import build.raft.app.data.SharedHomeState
import build.raft.app.model.SyncResumeResponse
import build.raft.app.nav.LocalRaftStackRootCover
import build.raft.app.nav.RaftMobilePageStackDisplay
import build.raft.app.nav.RaftPageStack
import build.raft.app.runRobolectricComposeUiTest
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #proj-mobile:#603 review: Home's selection of a conversation it pushes, held while the push slides
 * in, on the real phone page stack and the real shell store. A push undone mid slide (back, a pop to
 * the shell) leaves nothing selected on the visible Home, so its realtime unread keeps counting
 * (#299); a server switch during the slide drops the old server's selection; a settled push selects
 * the conversation as before.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppShellHomePushSelectionUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val homeIntents = mutableListOf<SharedHomeIntent>()
    private val activityIntents = mutableListOf<SharedActivityIntent>()
    private val shellStore =
        SharedHomeShellStore(
            homeState = MutableStateFlow(SharedHomeState()),
            activityState = MutableStateFlow(SharedActivityState()),
            searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
            dispatchHome = homeIntents::add,
            dispatchActivity = activityIntents::add,
            dispatchSearchSaved = { _: SharedHomeSearchSavedIntent -> },
            refreshActivitySummary = { _, _ -> },
            scope = storeScope,
            selectedConversationSeen = { true },
        )
    private var liveServerId: String? = SERVER_A
    private var selection: AppShellHomePushSelection? = null

    @AfterTest
    fun tearDown() {
        storeScope.cancel()
    }

    @Composable
    private fun Host(stack: RaftPageStack) {
        RaftMobilePageStackDisplay(stack) { page ->
            if (page === stack.pages.first()) {
                // As RaftAppShellReadyContent builds it.
                val scope = rememberCoroutineScope()
                val cover = LocalRaftStackRootCover.current
                selection =
                    remember(scope, cover) {
                        AppShellHomePushSelection(
                            scope = scope,
                            cover = cover,
                            homeShellStore = shellStore,
                            currentServerId = { liveServerId },
                            returnSelection = { null },
                        )
                    }
            }
            Box(Modifier)
        }
    }

    /** Home opens [CONVERSATION] the way the shell does: the open, the row's report, the push. */
    private fun openFromHome(stack: RaftPageStack) {
        val selection = selection!!
        selection.openConversation(CONVERSATION, SERVER_A, opensWithPush = true)
        selection.dispatchHomeIntent(SharedHomeIntent.SelectConversation(CONVERSATION))
        stack.open("thread", JsonObject(mapOf("threadId" to JsonPrimitive(CONVERSATION))), from = stack.pages.first())
    }

    private fun assertNothingSelected() {
        assertNull(shellStore.state.value.selectedConversationId, "the shell selection")
        assertFalse(
            homeIntents.any { it is SharedHomeIntent.SelectConversation },
            "the Home store selected the conversation: $homeIntents",
        )
        assertFalse(selection!!.holding)
        assertNull(selection!!.heldConversationId)
    }

    /** A live message on Home: null = its conversation's unread is counted, not suppressed as open. */
    private fun realtimeActiveConversation(): String? {
        shellStore.dispatch(SharedHomeShellIntent.SetSurfaceVisible(true))
        activityIntents.clear()
        shellStore.dispatch(
            SharedHomeShellIntent.ApplyRealtimeEvent(
                SERVER_A,
                SyncResumeResponse(messages = emptyList(), currentSeq = 1L, hasMore = false),
            )
        )
        return activityIntents.filterIsInstance<SharedActivityIntent.ApplyRealtimeSummaryEvent>().single().activeConversationId
    }

    @Test
    fun aSettledPushSelectsTheConversationOnceItSettled() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            setContent { Host(stack) }
            waitForIdle()

            mainClock.autoAdvance = false
            runOnIdle { openFromHome(stack) }
            advanceFrames(PushThenMidSlideFrames)
            runOnIdle {
                assertNull(shellStore.state.value.selectedConversationId, "nothing lands mid slide")
                assertEquals(CONVERSATION, selection!!.heldConversationId, "the opening conversation counts as on screen")
            }
            mainClock.autoAdvance = true
            waitForIdle()

            assertEquals(CONVERSATION, shellStore.state.value.selectedConversationId)
            assertTrue(SharedHomeIntent.SelectConversation(CONVERSATION) in homeIntents)
            assertNull(selection!!.heldConversationId)
            assertEquals(CONVERSATION, realtimeActiveConversation(), "the open conversation's unread is suppressed")
        }

    @Test
    fun aPushUndoneMidSlideLeavesNothingSelectedAndUnreadCounts() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            setContent { Host(stack) }
            waitForIdle()

            mainClock.autoAdvance = false
            runOnIdle { openFromHome(stack) }
            advanceFrames(PushThenMidSlideFrames)
            runOnIdle {
                assertTrue(selection!!.holding, "the push still slides in")
                stack.back()
            }
            advanceFrames(1)
            mainClock.autoAdvance = true
            waitForIdle()

            assertEquals(1, stack.pages.size)
            assertNothingSelected()
            // What the shell's hide → show return effect wrote before: the selection cleared, forwarded to Home.
            assertEquals(SharedHomeIntent.ClearSelectedConversation, homeIntents.last())
            assertNull(realtimeActiveConversation(), "Home keeps counting the conversation's unread")
        }

    @Test
    fun aPopToTheShellMidSlideLeavesNothingSelected() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            setContent { Host(stack) }
            waitForIdle()

            mainClock.autoAdvance = false
            runOnIdle { openFromHome(stack) }
            advanceFrames(PushThenMidSlideFrames)
            runOnIdle {
                assertTrue(selection!!.holding)
                // Pager.popToAppShellRoot (a notification opening Activity).
                stack.open(
                    RAFT_APP_SHELL_PAGE,
                    JsonObject(mapOf(RAFT_CLEAR_TO_SHELL_ROOT to JsonPrimitive(true))),
                    from = stack.pages.last(),
                )
            }
            advanceFrames(1)
            mainClock.autoAdvance = true
            waitForIdle()

            assertEquals(1, stack.pages.size)
            assertNothingSelected()
            assertNull(realtimeActiveConversation())
        }

    @Test
    fun aServerSwitchMidSlideDropsTheHeldSelection() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            setContent { Host(stack) }
            waitForIdle()

            mainClock.autoAdvance = false
            runOnIdle { openFromHome(stack) }
            advanceFrames(PushThenMidSlideFrames)
            runOnIdle {
                // The server menu / a notification switches servers: SetSelectedConversation(null) +
                // SelectServer(B), with the held selection cancelled first.
                selection!!.cancel("server_switch")
                liveServerId = SERVER_B
                shellStore.dispatch(SharedHomeShellIntent.SetSelectedConversation(null))
            }
            mainClock.autoAdvance = true
            waitForIdle()

            assertNothingSelected()
        }

    @Test
    fun aServerChangeNoCancelSawStillDropsTheHeldSelection() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            setContent { Host(stack) }
            waitForIdle()

            mainClock.autoAdvance = false
            runOnIdle { openFromHome(stack) }
            advanceFrames(PushThenMidSlideFrames)
            runOnIdle { liveServerId = SERVER_B }
            mainClock.autoAdvance = true
            waitForIdle()

            assertNothingSelected()
        }

    /** Frames on a paused clock: each one sees the snapshot writes made before it (#6596's IME test). */
    private fun ComposeUiTest.advanceFrames(count: Int) {
        repeat(count) {
            Snapshot.sendApplyNotifications()
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
    }

    private companion object {
        /** The push frame plus ~100ms of the 300ms slide at 16ms a frame. */
        const val PushThenMidSlideFrames = 7
        const val CONVERSATION = "channel-1"
        const val SERVER_A = "server-a"
        const val SERVER_B = "server-b"
    }
}
