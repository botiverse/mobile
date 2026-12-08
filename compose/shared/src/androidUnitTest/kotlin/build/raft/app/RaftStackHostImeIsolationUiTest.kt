package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.RaftHostImeInsets
import build.raft.app.compat.ui.raftImeBottomPx
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.nav.LocalRaftStackPageInMotion
import build.raft.app.nav.RaftMobilePageStackDisplay
import build.raft.app.nav.RaftPageStack
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.shell.RaftAppShellScope
import build.raft.app.shell.RaftAppShellSurface
import build.raft.app.shell.RaftBottomTabItemPayload
import build.raft.app.shell.raftImeVisible
import build.raft.app.thread.THREAD_PAGE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression test for `#proj-mobile:#460` PR 1 (stack-boundary IME isolation + edge-derived
 * `raftImeVisible()`):
 * 1. Across 54 IME animation frames (`0 -> 1158 -> 0`) on a 2-layer pushed stack over the root
 *    app shell, covered pages (root shell and parent thread) suffer 0 recompositions and observe
 *    0px IME.
 * 2. The top page observes every frame synchronously via `effectiveImeBottomPx`, while
 *    `raftImeVisible()` only flips on the `0 <-> >0` edges (at most 2 recompositions across all
 *    54 frames).
 * 3. Popping back to the parent page preserves the exact same `LocalRaftHostImeInsets` proxy
 *    instance (`===`) without `staticCompositionLocalOf` churn and immediately reconnects live IME.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class RaftStackHostImeIsolationUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun coveredStackPagesDoNotRecomposeAcrossFiftyFourImeFramesAndProxyIdentityStaysStable() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val windowHostIme = RaftHostImeInsets()
            var rootShellCompositions = 0
            var parentThreadCompositions = 0
            var topImeVisibleCompositions = 0
            var rootProxyOnFirstCompose: RaftHostImeInsets? = null
            var rootProxyLatest: RaftHostImeInsets? = null
            var parentProxyOnFirstCompose: RaftHostImeInsets? = null
            var parentProxyLatest: RaftHostImeInsets? = null
            var topProxyLatest: RaftHostImeInsets? = null
            var lastRootImeVisible = false
            var lastRootObservedImePx = -1
            var lastParentObservedImePx = -1
            var lastTopObservedImePx = -1
            var lastTopImeVisible = false

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftHostImeInsets provides windowHostIme,
                ) {
                    RaftDesignSystemTheme {
                        RaftMobilePageStackDisplay(stack) { page ->
                            val density = LocalDensity.current
                            val ime = WindowInsets.ime
                            when {
                                page.args.pageName == RAFT_APP_SHELL_PAGE -> {
                                    val host = LocalRaftHostImeInsets.current
                                    if (rootProxyOnFirstCompose == null) rootProxyOnFirstCompose = host
                                    rootProxyLatest = host
                                    lastRootObservedImePx = raftImeBottomPx(ime, host, density)
                                    lastRootImeVisible = raftImeVisible()
                                    SideEffect { rootShellCompositions += 1 }
                                    RaftAppShellSurface(
                                        shellScope = RaftAppShellScope(
                                            topSafeArea = 44.dp,
                                            bottomSafeArea = 24.dp,
                                            bottomTabBarContentInset = 92.dp,
                                            bottomTabBarOverlaysContent = false,
                                        ),
                                        bottomTabs = listOf(
                                            RaftBottomTabItemPayload(key = "home", label = "Home", selected = true),
                                        ),
                                        onBottomTabSelected = {},
                                        showBottomTabs = true,
                                    ) {
                                        Box(Modifier.fillMaxSize())
                                    }
                                }
                                page.args.pageData["slot"] == JsonPrimitive("parent") -> {
                                    val host = LocalRaftHostImeInsets.current
                                    if (parentProxyOnFirstCompose == null) parentProxyOnFirstCompose = host
                                    parentProxyLatest = host
                                    lastParentObservedImePx = raftImeBottomPx(ime, host, density)
                                    SideEffect { parentThreadCompositions += 1 }
                                    Box(Modifier.fillMaxSize())
                                }
                                else -> {
                                    topProxyLatest = LocalRaftHostImeInsets.current
                                    lastTopImeVisible = raftImeVisible()
                                    SideEffect { topImeVisibleCompositions += 1 }
                                    Box(Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                }
            }
            waitForIdle()

            // Push parent thread, then reply thread on top (3 layers: shell -> parent -> reply).
            runOnIdle {
                stack.open(
                    THREAD_PAGE,
                    JsonObject(mapOf("slot" to JsonPrimitive("parent"))),
                    from = stack.pages.last(),
                )
            }
            mainClock.advanceTimeBy(600)
            waitForIdle()
            runOnIdle {
                stack.open(
                    THREAD_PAGE,
                    JsonObject(mapOf("slot" to JsonPrimitive("reply"))),
                    from = stack.pages.last(),
                )
            }
            mainClock.advanceTimeBy(600)
            waitForIdle()

            val rootBeforeIme = rootShellCompositions
            val parentBeforeIme = parentThreadCompositions
            val topVisibleBeforeIme = topImeVisibleCompositions
            assertEquals(0, lastParentObservedImePx)

            // Drive 54 frames: 27 frames opening 0 -> 1158, 27 frames closing 1158 -> 0.
            val openFrames = (1..27).map { step -> (step * 1158) / 27 }
            val closeFrames = (26 downTo 0).map { step -> (step * 1158) / 27 }
            for (px in openFrames + closeFrames) {
                runOnIdle { windowHostIme.imeBottomPx = px }
                waitForIdle()
                lastTopObservedImePx = topProxyLatest?.effectiveImeBottomPx ?: -1
                assertEquals(px, lastTopObservedImePx, "Top page must mirror live IME synchronously")
                assertEquals(px > 0, lastTopImeVisible)
                assertEquals(0, parentProxyLatest?.effectiveImeBottomPx, "Covered parent proxy must stay 0")
                assertEquals(0, rootProxyLatest?.effectiveImeBottomPx, "Covered root shell proxy must stay 0")
                assertEquals(false, lastRootImeVisible, "Covered root shell must not observe IME visible")
            }

            // Covered root shell and covered parent thread had ZERO recompositions across all 54 frames.
            assertEquals(rootBeforeIme, rootShellCompositions, "Covered RaftAppShellSurface must not recompose during IME frames")
            assertEquals(parentBeforeIme, parentThreadCompositions, "Covered parent thread must not recompose during IME frames")
            // Top page's raftImeVisible() only flipped on 0->positive and positive->0 edges (2 recompositions).
            assertEquals(
                2,
                topImeVisibleCompositions - topVisibleBeforeIme,
                "raftImeVisible() must only invalidate on open/close edges across 54 IME frames",
            )

            // Pop reply thread: parent proxy identity must remain identical and immediately reconnect live IME.
            runOnIdle { stack.back() }
            mainClock.advanceTimeBy(600)
            waitForIdle()
            assertSame(parentProxyOnFirstCompose, parentProxyLatest)
            runOnIdle { windowHostIme.imeBottomPx = 720 }
            waitForIdle()
            assertEquals(720, lastParentObservedImePx)
            assertTrue(parentThreadCompositions > parentBeforeIme)

            // Pop parent thread back to root shell: root proxy identity stays identical and reconnects live IME.
            runOnIdle { windowHostIme.imeBottomPx = 0 }
            waitForIdle()
            runOnIdle { stack.back() }
            mainClock.advanceTimeBy(600)
            waitForIdle()
            assertSame(rootProxyOnFirstCompose, rootProxyLatest)
            runOnIdle { windowHostIme.imeBottomPx = 640 }
            waitForIdle()
            assertEquals(640, lastRootObservedImePx)
            assertEquals(true, lastRootImeVisible)
        }

    @Test
    fun pushedThreadIgnoresDepartingImeHideFramesDuringSlideAndReconnectsOnSettle() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val windowHostIme = RaftHostImeInsets().apply { imeBottomPx = 960 }
            var replyCompositions = 0
            var replyObservedImePx = -1
            var replyInMotion: Boolean? = null
            var replyProxyLatest: RaftHostImeInsets? = null

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftHostImeInsets provides windowHostIme,
                ) {
                    RaftDesignSystemTheme {
                        RaftMobilePageStackDisplay(stack) { page ->
                            val density = LocalDensity.current
                            val ime = WindowInsets.ime
                            if (page.args.pageData["slot"] == JsonPrimitive("reply")) {
                                val host = LocalRaftHostImeInsets.current
                                replyProxyLatest = host
                                replyInMotion = LocalRaftStackPageInMotion.current
                                replyObservedImePx = raftImeBottomPx(ime, host, density)
                                SideEffect { replyCompositions += 1 }
                            }
                            Box(Modifier.fillMaxSize())
                        }
                    }
                }
            }
            waitForIdle()

            // Open parent thread and settle with keyboard open (960px).
            runOnIdle {
                stack.open(
                    THREAD_PAGE,
                    JsonObject(mapOf("slot" to JsonPrimitive("parent"))),
                    from = stack.pages.last(),
                )
            }
            mainClock.advanceTimeBy(600)
            waitForIdle()
            assertEquals(960, windowHostIme.imeBottomPx)

            // Pause auto-advance so the push slide stays in motion while outgoing IME animates down.
            mainClock.autoAdvance = false
            runOnIdle {
                stack.open(
                    THREAD_PAGE,
                    JsonObject(mapOf("slot" to JsonPrimitive("reply"))),
                    from = stack.pages.last(),
                )
            }
            Snapshot.sendApplyNotifications()
            repeat(3) {
                if (replyCompositions == 0) {
                    mainClock.advanceTimeByFrame()
                    waitForIdle()
                }
            }
            assertTrue(replyCompositions > 0, "incoming pushed thread must compose on initial slide frame")
            assertEquals(true, replyInMotion, "incoming pushed thread must still be in motion")
            val compositionsAtSlideStart = replyCompositions
            assertEquals(0, replyObservedImePx, "incoming pushed thread must start at 0px during slide")

            // Stream 10 frames of departing IME dismissal (900 -> 0) mid-slide.
            for (px in listOf(900, 810, 720, 630, 540, 450, 360, 240, 120, 0)) {
                runOnIdle { windowHostIme.imeBottomPx = px }
                Snapshot.sendApplyNotifications()
                mainClock.advanceTimeByFrame()
                waitForIdle()
                assertEquals(true, replyInMotion, "incoming thread should still be sliding in at ime=$px")
                assertEquals(0, replyProxyLatest?.effectiveImeBottomPx, "sliding-in thread must stay at 0px during departing IME hide")
            }
            assertEquals(
                compositionsAtSlideStart,
                replyCompositions,
                "sliding-in thread must not recompose for departing IME hide frames",
            )

            // Let the 300ms slide settle; opening the keyboard afterward connects synchronously.
            mainClock.autoAdvance = true
            mainClock.advanceTimeBy(600)
            waitForIdle()
            assertEquals(false, replyInMotion, "incoming thread must settle after slide completes")
            runOnIdle { windowHostIme.imeBottomPx = 780 }
            waitForIdle()
            assertEquals(780, replyObservedImePx)
        }
}
