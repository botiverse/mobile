package build.raft.app.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import build.raft.app.HomeDestinationSaved
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.compat.ui.LocalRaftPageShown
import build.raft.app.runRobolectricComposeUiTest
import build.raft.app.settings.AppShellRailSearchKey
import build.raft.app.settings.AppShellStackRootTabEffect
import build.raft.app.settings.AppShellTraceSurfaceEffect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #proj-mobile:#603: a page pushed over the root page (the app shell) covers it without changing what
 * the shell shows until the push settles. During the slide the shell keeps its lifecycle (no
 * `viewDidDisappear`), keeps [LocalRaftPageShown] and does not recompose; only its input
 * ([LocalRaftPageActive]: back handlers) goes off at once. After the settle it is stopped as before.
 * A push undone mid slide returns to the shell with no lifecycle dip.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RaftStackRootCoverUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class Probe {
        var shellLifecycle: Lifecycle? = null
        val shellEvents = mutableListOf<Lifecycle.Event>()
        var shellActive = true
        var shellShown = true
        var shownReaderCompositions = 0
        var cover: RaftStackRootCover? = null
        var awaitRequested by mutableStateOf(false)
        var awaited = false
        var outcome: RaftStackRootPushOutcome? = null
    }

    @Composable
    private fun Host(
        stack: RaftPageStack,
        probe: Probe,
        transitions: RaftStackTransitionListener? = null,
        rootSurface: (() -> String?)? = null,
    ) {
        RaftMobilePageStackDisplay(stack, transitions = transitions, rootSurface = rootSurface) { page ->
            if (page === stack.pages.first()) {
                val owner = LocalLifecycleOwner.current
                probe.shellLifecycle = owner.lifecycle
                DisposableEffect(owner) {
                    val observer = LifecycleEventObserver { _, event -> probe.shellEvents += event }
                    owner.lifecycle.addObserver(observer)
                    onDispose { owner.lifecycle.removeObserver(observer) }
                }
                probe.cover = LocalRaftStackRootCover.current
                ActiveReader(probe)
                ShownReader(probe)
                CoverAwaiter(probe)
                Box(Modifier.testTag(SHELL))
            } else {
                Box(Modifier.testTag(PAGE))
            }
        }
    }

    @Composable
    private fun ActiveReader(probe: Probe) {
        val active = LocalRaftPageActive.current
        SideEffect { probe.shellActive = active }
    }

    @Composable
    private fun CoverAwaiter(probe: Probe) {
        val cover = LocalRaftStackRootCover.current
        val requested = probe.awaitRequested
        LaunchedEffect(requested) {
            if (requested && cover != null) {
                probe.outcome = cover.awaitPushSettled()
                probe.awaited = true
            }
        }
    }

    /** Stands for the shell's Home tab: it reads [LocalRaftPageShown] the way the child tab page does. */
    @Composable
    private fun ShownReader(probe: Probe) {
        val shown = LocalRaftPageShown.current
        SideEffect {
            probe.shellShown = shown
            probe.shownReaderCompositions++
        }
    }

    @Test
    fun aPushKeepsTheShellResumedAndShownUntilItSettles() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val probe = Probe()
            setContent { Host(stack, probe) }
            waitForIdle()
            assertEquals(Lifecycle.State.RESUMED, probe.shellLifecycle!!.currentState)
            val compositionsBefore = probe.shownReaderCompositions
            probe.shellEvents.clear()

            mainClock.autoAdvance = false
            runOnIdle {
                probe.awaitRequested = true
                stack.open("about", JsonObject(emptyMap()), from = stack.pages.first())
            }
            // The push frame, then about a third of the 300ms slide.
            advanceFrames(PushThenMidSlideFrames)
            runOnIdle {
                assertEquals(true, probe.cover?.coveredInPush, "the push still slides in over the shell")
                assertFalse(probe.shellActive, "the covered shell's input (back handlers) goes off at once")
                assertTrue(probe.shellShown, "the shell keeps showing its content during the slide")
                assertEquals(Lifecycle.State.RESUMED, probe.shellLifecycle!!.currentState)
                assertTrue(probe.shellEvents.isEmpty(), "no lifecycle change mid slide: ${probe.shellEvents}")
                assertEquals(compositionsBefore, probe.shownReaderCompositions, "the shell's content recomposed mid slide")
                assertFalse(probe.awaited, "awaitPushSettled returned before the push settled")
            }

            mainClock.autoAdvance = true
            waitForIdle()
            assertEquals(false, probe.cover?.coveredInPush)
            assertFalse(
                probe.shellLifecycle!!.currentState.isAtLeast(Lifecycle.State.STARTED),
                "settled: the covered shell is stopped, ${probe.shellLifecycle!!.currentState}",
            )
            assertFalse(probe.shellShown, "settled: the covered shell no longer shows its content")
            assertTrue(probe.awaited, "awaitPushSettled returns once the push settled")
            assertEquals(RaftStackRootPushOutcome.Settled, probe.outcome)
        }

    @Test
    fun aPushKeepsTheCoveredShellTabUnrecomposedThroughOnTransitionEndedThenStopsAfterSettle() =
        runRobolectricComposeUiTest {
            // #proj-mobile:#638: on the final slide frame (slide.value == 0f), motion.rootShown must
            // stay true until LaunchedEffect sets motion.settledTop and closes transitions.onSettled,
            // so the covered shell tab does not run its LocalRaftPageShown=false teardown inside the
            // transition measurement window (shell_tab_recompositions == 0 at onTransitionEnded).
            val stack = RaftPageStack()
            val probe = Probe()
            var compositionsAtStart = -1
            var compositionsAtEnd = -1
            var endedOutcome: RaftStackTransitionOutcome? = null
            val listener =
                object : RaftStackTransitionListener {
                    override fun onTransitionStarted(
                        kind: RaftStackTransitionKind,
                        fromPage: String,
                        toPage: String,
                        fromSurface: String?,
                        toSurface: String?,
                    ) {
                        if (kind == RaftStackTransitionKind.Push) {
                            compositionsAtStart = probe.shownReaderCompositions
                        }
                    }

                    override fun onTransitionEnded(outcome: RaftStackTransitionOutcome) {
                        endedOutcome = outcome
                        compositionsAtEnd = probe.shownReaderCompositions
                    }
                }
            setContent { Host(stack, probe, transitions = listener) }
            waitForIdle()
            probe.shellEvents.clear()

            runOnIdle {
                probe.awaitRequested = true
                stack.open("about", JsonObject(emptyMap()), from = stack.pages.first())
            }
            waitForIdle()

            assertEquals(RaftStackTransitionOutcome.Completed, endedOutcome, "push transition must complete")
            assertTrue(compositionsAtStart >= 1, "initial shell composition recorded")
            assertEquals(
                compositionsAtStart,
                compositionsAtEnd,
                "covered shell tab must not recompose (LocalRaftPageShown=false) before onTransitionEnded",
            )
            // After the post-settle frame runs, the covered shell is cleanly stopped and hidden.
            assertFalse(probe.shellShown, "post-settle: covered shell is hidden")
            assertFalse(
                probe.shellLifecycle!!.currentState.isAtLeast(Lifecycle.State.STARTED),
                "post-settle: covered shell is stopped, ${probe.shellLifecycle!!.currentState}",
            )
            assertTrue(probe.awaited)
            assertEquals(RaftStackRootPushOutcome.Settled, probe.outcome)
        }

    @Test
    fun aPushReadsLiveRootTabSurfaceAfterInPlaceTabSwitchWithoutExtraShellRecompositions() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val probe = Probe()
            val rootTab = RaftStackRootTab().apply {
                tab = "home"
                traceSurface = "home"
            }
            val started = mutableListOf<String>()
            var compositionsAtPushStart = -1
            var compositionsAtPushEnd = -1
            val listener =
                object : RaftStackTransitionListener {
                    override fun onTransitionStarted(
                        kind: RaftStackTransitionKind,
                        fromPage: String,
                        toPage: String,
                        fromSurface: String?,
                        toSurface: String?,
                    ) {
                        started += "${kind.wire}:${fromSurface.orEmpty()}>${toSurface.orEmpty()}"
                        if (kind == RaftStackTransitionKind.Push) {
                            compositionsAtPushStart = probe.shownReaderCompositions
                        }
                    }

                    override fun onTransitionEnded(outcome: RaftStackTransitionOutcome) {
                        if (compositionsAtPushEnd < 0) {
                            compositionsAtPushEnd = probe.shownReaderCompositions
                        }
                    }
                }
            setContent {
                Host(
                    stack = stack,
                    probe = probe,
                    transitions = listener,
                    rootSurface = { rootTab.traceSurface },
                )
            }
            waitForIdle()
            val baselineCompositions = probe.shownReaderCompositions

            // Simulate an in-place tab switch inside the app shell without touching stack.pages.
            runOnIdle {
                rootTab.tab = "tasks"
                rootTab.traceSurface = "tasks"
            }
            waitForIdle()
            assertEquals(
                baselineCompositions,
                probe.shownReaderCompositions,
                "updating plain RaftStackRootTab.traceSurface must not recompose the stack display",
            )

            runOnIdle {
                stack.open("about", JsonObject(emptyMap()), from = stack.pages.first())
            }
            waitForIdle()
            runOnIdle {
                stack.back()
            }
            waitForIdle()

            assertEquals(listOf("push:tasks>", "pop:>tasks"), started)
            assertEquals(
                compositionsAtPushStart,
                compositionsAtPushEnd,
                "reading live rootSurface must not recompose the covered shell tab during push",
            )
        }

    @Test
    fun unrelatedParentRecompositionDoesNotClobberRefinedShellTraceSurface() =
        runRobolectricComposeUiTest {
            RaftAppShellTraceSurfaceRegistry.clearForTests()
            val windowId = "test:shell:window:1"
            val rootTab = RaftStackRootTab()
            var selectedTab by mutableStateOf("home")
            var homeDestination by mutableStateOf<String?>(HomeDestinationSaved)
            var railInline by mutableStateOf<String?>(null)
            var unrelatedTick by mutableIntStateOf(0)
            var parentCompositions = 0
            try {
                setContent {
                    CompositionLocalProvider(LocalRaftStackRootTab provides rootTab) {
                        val selectedTabState = remember { mutableStateOf("home") }
                        selectedTabState.value = selectedTab
                        // Read unrelated state so parent recomposes while AppShellTraceSurfaceEffect skips.
                        val tick = unrelatedTick
                        SideEffect { if (tick >= 0) parentCompositions++ }
                        AppShellStackRootTabEffect(
                            selectedTabState = selectedTabState,
                            windowId = windowId,
                        )
                        AppShellTraceSurfaceEffect(
                            windowId = windowId,
                            selectedTab = selectedTab,
                            selectedHomeDestination = homeDestination,
                            railInlineSecondaryDestination = railInline,
                        )
                    }
                }
                waitForIdle()
                assertEquals("saved", rootTab.traceSurface)
                assertEquals("saved", RaftAppShellTraceSurfaceRegistry.surfaceForWindow(windowId))

                val before = parentCompositions
                runOnIdle { unrelatedTick += 1 }
                waitForIdle()
                assertTrue(parentCompositions > before, "parent must recompose on unrelated state change")
                assertEquals("saved", rootTab.traceSurface, "unrelated recomposition must not clobber Home secondary surface")
                assertEquals("saved", RaftAppShellTraceSurfaceRegistry.surfaceForWindow(windowId))

                runOnIdle { railInline = AppShellRailSearchKey }
                waitForIdle()
                assertEquals("search", rootTab.traceSurface)
                assertEquals("search", RaftAppShellTraceSurfaceRegistry.surfaceForWindow(windowId))

                runOnIdle { unrelatedTick += 1 }
                waitForIdle()
                assertEquals("search", rootTab.traceSurface, "unrelated recomposition must not clobber rail inline surface")
                assertEquals("search", RaftAppShellTraceSurfaceRegistry.surfaceForWindow(windowId))
            } finally {
                RaftAppShellTraceSurfaceRegistry.clearForTests()
            }
        }

    @Test
    fun aPushUndoneMidSlideReturnsToTheShellWithNoLifecycleDip() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val probe = Probe()
            setContent { Host(stack, probe) }
            waitForIdle()
            probe.shellEvents.clear()

            mainClock.autoAdvance = false
            runOnIdle {
                probe.awaitRequested = true
                stack.open("about", JsonObject(emptyMap()), from = stack.pages.first())
            }
            advanceFrames(PushThenMidSlideFrames)
            runOnIdle {
                assertEquals(true, probe.cover?.coveredInPush, "the push is still sliding in when it is undone")
                assertEquals(Lifecycle.State.RESUMED, probe.shellLifecycle!!.currentState)
                stack.back()
            }
            advanceFrames(1)
            mainClock.autoAdvance = true
            waitForIdle()

            assertEquals(1, stack.pages.size)
            assertEquals(Lifecycle.State.RESUMED, probe.shellLifecycle!!.currentState)
            assertTrue(probe.shellEvents.isEmpty(), "the shell went through ${probe.shellEvents}")
            assertTrue(probe.shellActive)
            assertTrue(probe.shellShown)
            assertTrue(probe.awaited, "an undone push ends the wait too")
            assertEquals(RaftStackRootPushOutcome.Undone, probe.outcome, "the wait tells an undone push apart")
        }

    /** Frames on a paused clock: each one sees the snapshot writes made before it (#6596's IME test). */
    private fun androidx.compose.ui.test.ComposeUiTest.advanceFrames(count: Int) {
        repeat(count) {
            Snapshot.sendApplyNotifications()
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
    }

    @Test
    fun theRootCoverRulesForTheLifecycleCap() {
        // Settled shell on top.
        assertEquals(Lifecycle.State.RESUMED, raftStackRootMaxLifecycle(top = true, settled = true, coveredInPush = false))
        // A push sliding in over the settled shell: unchanged.
        val covered = raftStackRootCoveredInPush(top = false, settled = true, rootShown = true)
        assertTrue(covered)
        assertEquals(Lifecycle.State.RESUMED, raftStackRootMaxLifecycle(top = false, settled = true, coveredInPush = covered))
        // Settled push (the pushed page is the settled top page): stopped.
        assertFalse(raftStackRootCoveredInPush(top = false, settled = false, rootShown = false))
        assertEquals(Lifecycle.State.CREATED, raftStackRootMaxLifecycle(top = false, settled = false, coveredInPush = false))
        // Predictive back from a page over the shell: the page, not the shell, is the settled top.
        assertFalse(raftStackRootCoveredInPush(top = false, settled = false, rootShown = true))
        // A pop landing on the shell, not settled yet.
        assertEquals(Lifecycle.State.STARTED, raftStackRootMaxLifecycle(top = true, settled = false, coveredInPush = false))
    }

    private companion object {
        /** The push frame plus ~100ms of the 300ms slide at 16ms a frame. */
        const val PushThenMidSlideFrames = 7
        const val SHELL = "shell"
        const val PAGE = "page"
    }
}
