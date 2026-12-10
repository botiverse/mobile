package build.raft.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.text.TextStyle
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.nav.RaftMobilePageStackDisplay
import build.raft.app.nav.RaftPageStack
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Android crash "Cannot read CompositionLocal because the Modifier node is not currently attached"
 * from TextFieldSizeNode.update(TextStyle) (Hands 16c6de8c: a Navigation 3 stack move 27 ms after
 * tapping a thread reply entry). Navigation 3 moves a stack entry between scenes as movable
 * content; a text field in a lazy row whose text style changes in the frame of the move gets its
 * modifier update on the moved, detached node, and TextFieldSizeNode.update reads
 * LocalFontFamilyResolver. Robolectric runs the Android foundation artifact, and the app pins the
 * patched androidx.compose.foundation:foundation-android 1.12.1-raft.2
 * (third_party/compose-foundation-1.12.1: the update returns early while the node is detached, and
 * onAttach builds the min size state again), so the push below must complete without the crash.
 * The same harness as [ThreadSelectableTextStackMoveUiTest], with a text field instead of a
 * selectable text.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
class ThreadTextFieldStackMoveUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var tick by mutableIntStateOf(0)
    private var ticking by mutableStateOf(false)

    /** A new text style on every frame: each one is a new TextFieldSizeElement, so an update. */
    private val tickStyle: TextStyle
        get() = TextStyle(color = if (tick % 2 == 0) Color.Black else Color.DarkGray)

    private fun ComposeUiTest.showChat(body: @Composable () -> Unit): RaftPageStack {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val stack = RaftPageStack()
        setContent {
            // Outside the moved page. NavDisplay's scene changes a frame or more after the stack
            // (SeekableTransitionState.animateTo runs in an effect), so the row changes every frame.
            LaunchedEffect(ticking) {
                while (ticking) withFrameNanos { tick++ }
            }
            RaftMobilePageStackDisplay(stack) { page ->
                if (page.args.pageName == CHAT) {
                    val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                    CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                        RaftDesignSystemTheme { body() }
                    }
                }
            }
        }
        runOnIdle { stack.open(CHAT, JsonObject(emptyMap()), from = stack.pages.first()) }
        waitForIdle()
        return stack
    }

    /** Pushes a page over the chat with the row's text style changing on every frame around it. */
    private fun ComposeUiTest.pushWithStyleChangingEveryFrame(stack: RaftPageStack) {
        mainClock.autoAdvance = false
        runOnIdle { ticking = true }
        repeat(FRAMES_BEFORE) { mainClock.advanceTimeByFrame() }
        runOnIdle { stack.open(COVERING_PAGE, JsonObject(emptyMap()), from = stack.pages.last()) }
        repeat(FRAMES_AFTER) { mainClock.advanceTimeByFrame() }
        runOnIdle { ticking = false }
        mainClock.autoAdvance = true
        waitForIdle()
    }

    /** Runs the push in a fresh test and returns the first error it threw, if any, and the top page. */
    private fun pushOver(body: @Composable () -> Unit): Pair<Throwable?, String?> {
        var crash: Throwable? = null
        var topPage: String? = null
        // Were the crash back, tearing the broken tree down would throw a follow-up error: keep the first.
        runCatching {
            runRobolectricComposeUiTest {
                val stack = showChat { LazyColumn(Modifier.fillMaxSize()) { item { body() } } }
                crash = runCatching { pushWithStyleChangingEveryFrame(stack) }.exceptionOrNull()
                topPage = stack.pages.last().args.pageName
            }
        }.onFailure { if (crash == null) crash = it }
        return crash to topPage
    }

    /** BasicTextField(value, ...): CoreTextField's textFieldMinSize is the TextFieldSizeNode. */
    @Test
    fun aValueTextFieldWhoseStyleChangesDuringThePushCompletesTheStackMove() {
        val (crash, topPage) = pushOver {
            var value by remember { mutableStateOf(DRAFT) }
            BasicTextField(value = value, onValueChange = { value = it }, textStyle = tickStyle)
        }
        assertNull(crash, "the stack move threw: ${crash?.stackTraceToString()}")
        assertEquals(COVERING_PAGE, topPage, "the pushed page is on top once the move has run")
    }

    /** BasicTextField(state, ...): the state-based field has the same TextFieldSizeNode. */
    @Test
    fun aStateTextFieldWhoseStyleChangesDuringThePushCompletesTheStackMove() {
        val (crash, topPage) = pushOver {
            BasicTextField(state = rememberTextFieldState(DRAFT), textStyle = tickStyle)
        }
        assertNull(crash, "the stack move threw: ${crash?.stackTraceToString()}")
        assertEquals(COVERING_PAGE, topPage, "the pushed page is on top once the move has run")
    }

    private companion object {
        const val FRAMES_BEFORE = 3
        const val FRAMES_AFTER = 40
        const val CHAT = "compose_thread"
        const val COVERING_PAGE = "compose_artifact_viewer"
        const val DRAFT = "A reply draft"
    }
}
