package build.raft.app.nav

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import build.raft.app.thread.raftThreadComposerLiveKeyboardPadding
import kotlin.math.roundToInt
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.compat.ui.RaftHostImeInsets
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.runRobolectricComposeUiTest
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.thread.THREAD_PAGE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * dm:@artin:#236 (Android): on a chat page, a predictive back gesture started and then cancelled
 * (let go back onto the same page) left the page's composer behind the keyboard the next time the
 * keyboard opened. While the gesture previews the page below, NavDisplay's previous scene (the page
 * below on top, entering, its seek not "running") counted as settled and wrote that page into
 * [RaftMobileStackMotion.settledTop]; the chat on top then read as not settled, so its host IME proxy
 * ([build.raft.app.compat.ui.RaftProvideStackPageHostImeInsets], `raftStackPageHostImeActive`: a
 * pushed page connects once settled) reported a 0px keyboard and the page was inactive, and the cancel
 * did not give it back. The page on top stays the settled one through a preview, and after a cancel
 * it follows the window keyboard and is active.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class RaftStackPredictiveBackCancelImeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val windowIme = RaftHostImeInsets()
    private var dispatcher: OnBackPressedDispatcher? = null
    private val imeBySlot = HashMap<String, RaftHostImeInsets?>()
    private val activeBySlot = HashMap<String, Boolean>()
    private val inMotionBySlot = HashMap<String, Boolean>()
    private var composerBottomPx = -1
    private var topRootBottomPx = -1

    private fun ComposeUiTest.showStack(): RaftPageStack {
        val stack = RaftPageStack()
        setContent {
            dispatcher = LocalContext.current.componentActivity().onBackPressedDispatcher
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftHostImeInsets provides windowIme,
            ) {
                RaftDesignSystemTheme {
                    RaftMobilePageStackDisplay(stack) { page ->
                        val slot = (page.args.pageData["slot"] as? JsonPrimitive)?.content
                        if (page.args.pageName != RAFT_APP_SHELL_PAGE && slot != null) {
                            imeBySlot[slot] = LocalRaftHostImeInsets.current
                            activeBySlot[slot] = LocalRaftPageActive.current
                            inMotionBySlot[slot] = LocalRaftStackPageInMotion.current
                        }
                        if (slot == TOP) {
                            Column(Modifier.fillMaxSize().onGloballyPositioned { topRootBottomPx = (it.positionInRoot().y + it.size.height).roundToInt() }) {
                                Box(Modifier.fillMaxWidth().weight(1f))
                                Box(Modifier.fillMaxWidth().raftThreadComposerLiveKeyboardPadding(bottomSafeArea = 0.dp, keyboardInsetExcludesBottomSafeArea = true)) {
                                    Box(Modifier.fillMaxWidth().height(48.dp).onGloballyPositioned { composerBottomPx = (it.positionInRoot().y + it.size.height).roundToInt() })
                                }
                            }
                        } else {
                            Box(Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
        waitForIdle()
        return stack
    }

    private fun ComposeUiTest.push(stack: RaftPageStack, slot: String) {
        runOnIdle { stack.open(THREAD_PAGE, JsonObject(mapOf("slot" to JsonPrimitive(slot))), from = stack.pages.last()) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
    }

    private fun ComposeUiTest.assertTopFollowsTheKeyboard(stage: String, slot: String = TOP) {
        runOnIdle { windowIme.imeBottomPx = 720 }
        waitForIdle()
        assertEquals(720, imeBySlot[slot]?.effectiveImeBottomPx, "$stage: the chat on top lays out against the open keyboard")
        assertEquals(true, activeBySlot[slot], "$stage: the chat on top is the active page")
        assertEquals(false, inMotionBySlot[slot], "$stage: the chat on top is settled")
        runOnIdle { windowIme.imeBottomPx = 0 }
        waitForIdle()
        assertEquals(0, imeBySlot[slot]?.effectiveImeBottomPx, "$stage: the chat on top follows the keyboard closing")
    }

    private fun ComposeUiTest.startPredictiveBack() {
        runOnIdle {
            dispatcher!!.dispatchOnBackStarted(BackEventCompat(10f, 500f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher!!.dispatchOnBackProgressed(BackEventCompat(120f, 500f, 0.25f, BackEventCompat.EDGE_LEFT))
        }
        mainClock.advanceTimeBy(200)
        waitForIdle()
    }

    private fun ComposeUiTest.cancelledPredictiveBack(stack: RaftPageStack) {
        val pagesBefore = stack.pages.size
        startPredictiveBack()
        runOnIdle { dispatcher!!.dispatchOnBackCancelled() }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertEquals(pagesBefore, stack.pages.size, "a cancelled gesture keeps the page")
    }

    @Test
    fun aChatOverTheShellFollowsTheKeyboardAfterACancelledPredictiveBack() =
        runRobolectricComposeUiTest {
            val stack = showStack()
            push(stack, TOP)
            assertTopFollowsTheKeyboard("before the gesture")
            cancelledPredictiveBack(stack)
            assertTopFollowsTheKeyboard("after the cancelled gesture")
            cancelledPredictiveBack(stack)
            assertTopFollowsTheKeyboard("after a second cancelled gesture")
        }

    @Test
    fun aReplyOverAChatFollowsTheKeyboardAfterACancelledPredictiveBack() =
        runRobolectricComposeUiTest {
            val stack = showStack()
            push(stack, "parent")
            push(stack, TOP)
            assertTopFollowsTheKeyboard("before the gesture")
            cancelledPredictiveBack(stack)
            assertTopFollowsTheKeyboard("after the cancelled gesture")
        }

    @Test
    fun diagTheChatOnTopStaysActiveWhileThePreviewRuns() =
        runRobolectricComposeUiTest {
            val stack = showStack()
            push(stack, "parent")
            push(stack, TOP)
            startPredictiveBack()
            assertEquals(true, activeBySlot[TOP], "during the preview: the chat on top stays active")
            assertEquals(false, inMotionBySlot[TOP], "during the preview: the chat on top stays settled")
        }

    @Test
    fun diagSystemLikeCancelAnimatesProgressBackToZeroFirst() =
        runRobolectricComposeUiTest {
            val stack = showStack()
            push(stack, "parent")
            push(stack, TOP)
            runOnIdle { dispatcher!!.dispatchOnBackStarted(BackEventCompat(10f, 500f, 0f, BackEventCompat.EDGE_LEFT)) }
            for (p in listOf(0.05f, 0.1f, 0.2f, 0.3f, 0.2f, 0.1f, 0.05f, 0f)) {
                runOnIdle { dispatcher!!.dispatchOnBackProgressed(BackEventCompat(10f + 400f * p, 500f, p, BackEventCompat.EDGE_LEFT)) }
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }
            runOnIdle { dispatcher!!.dispatchOnBackCancelled() }
            mainClock.advanceTimeBy(600)
            waitForIdle()
            assertEquals(3, stack.pages.size)
            assertTopFollowsTheKeyboard("after a system-like cancel")
        }

    @Test
    fun diagFrameSteppedCancel() =
        runRobolectricComposeUiTest {
            val stack = showStack()
            push(stack, "parent")
            push(stack, TOP)
            mainClock.autoAdvance = false
            runOnIdle { dispatcher!!.dispatchOnBackStarted(BackEventCompat(10f, 500f, 0f, BackEventCompat.EDGE_LEFT)) }
            mainClock.advanceTimeByFrame()
            for (p in listOf(0.05f, 0.1f, 0.2f, 0.3f, 0.2f, 0.1f, 0f)) {
                runOnIdle { dispatcher!!.dispatchOnBackProgressed(BackEventCompat(10f + 400f * p, 500f, p, BackEventCompat.EDGE_LEFT)) }
                mainClock.advanceTimeByFrame()
            }
            runOnIdle { dispatcher!!.dispatchOnBackCancelled() }
            repeat(60) { mainClock.advanceTimeByFrame() }
            mainClock.autoAdvance = true
            waitForIdle()
            assertEquals(3, stack.pages.size)
            assertTopFollowsTheKeyboard("after a frame-stepped cancel")
        }

    @Test
    fun diagCancelRightAfterStart() =
        runRobolectricComposeUiTest {
            val stack = showStack()
            push(stack, "parent")
            push(stack, TOP)
            runOnIdle { dispatcher!!.dispatchOnBackStarted(BackEventCompat(10f, 500f, 0f, BackEventCompat.EDGE_LEFT)) }
            mainClock.advanceTimeByFrame()
            runOnIdle { dispatcher!!.dispatchOnBackCancelled() }
            mainClock.advanceTimeBy(600)
            waitForIdle()
            assertTopFollowsTheKeyboard("after a cancel right after the start")
        }

    @Test
    fun diagTheComposerRisesWithTheKeyboardAfterACancel() =
        runRobolectricComposeUiTest {
            val stack = showStack()
            push(stack, "parent")
            push(stack, TOP)
            runOnIdle { windowIme.imeBottomPx = 1006 }
            waitForIdle()
            val raisedBefore = composerBottomPx
            runOnIdle { windowIme.imeBottomPx = 0 }
            waitForIdle()
            val restingBefore = composerBottomPx
            check(raisedBefore < restingBefore) { "composer rises before the gesture: $raisedBefore vs $restingBefore" }
            cancelledPredictiveBack(stack)
            assertEquals(restingBefore, composerBottomPx, "resting composer after the cancel")
            runOnIdle { windowIme.imeBottomPx = 1006 }
            waitForIdle()
            assertEquals(raisedBefore, composerBottomPx, "composer rises with the keyboard after the cancel (root bottom $topRootBottomPx)")
        }

    /** The other way out of a preview still settles the page below once the gesture lands on it. */
    @Test
    fun aCommittedPredictiveBackSettlesTheChatBelowAndItFollowsTheKeyboard() =
        runRobolectricComposeUiTest {
            val stack = showStack()
            push(stack, "parent")
            push(stack, TOP)
            startPredictiveBack()
            runOnIdle { dispatcher!!.onBackPressed() }
            mainClock.advanceTimeBy(600)
            waitForIdle()
            assertEquals(2, stack.pages.size, "a released gesture pops the reply")
            assertTopFollowsTheKeyboard("after the committed gesture", slot = "parent")
        }

    private fun Context.componentActivity(): ComponentActivity {
        var context: Context = this
        while (context !is ComponentActivity) context = (context as ContextWrapper).baseContext
        return context
    }

    private companion object {
        const val TOP = "top"
    }
}
