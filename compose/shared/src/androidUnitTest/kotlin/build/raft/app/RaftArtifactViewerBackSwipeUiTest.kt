package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import build.raft.app.compat.json.JSONObject
import build.raft.designsystem.gesture.LocalRaftBackSwipeRegions
import build.raft.designsystem.gesture.RaftBackSwipeRegions
import build.raft.designsystem.gesture.RaftTakeBackSwipe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #wg-mobile-sync:#586: verifies that `RaftTakeBackSwipe` observes [RaftArtifactViewerSystemBack.canGoBackInPage]
 * so an iPhone edge swipe steps back through in-page Artifacts (Feed -> B -> C -> B -> Feed) and
 * releases back to native interactive pop once back on the Feed's anchor entry, while split columns
 * (`inColumn = true`) never take the swipe.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RaftArtifactViewerBackSwipeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun edgeSwipeStepsBackMultiHopAndHandlesOverlayFallthroughThenReleases() =
        runRobolectricComposeUiTest {
            val regions = RaftBackSwipeRegions()
            val systemBack = RaftArtifactViewerSystemBack()
            val bodyOwner = Any()
            var historyBacks = 0
            var closes = 0
            var overlayAsks = 0
            val backIntercept =
                RaftArtifactViewerBackIntercept(
                    supported = true,
                    timer = { _, _ -> ({}) },
                    newId = { "b-${overlayAsks + 1}" },
                )
            val interceptOwner = Any()
            backIntercept.attach(interceptOwner)
            backIntercept.update(interceptOwner) {
                overlayAsks += 1
                true
            }
            systemBack.attach(bodyOwner)
            systemBack.update(bodyOwner, pageReady = true) {
                historyBacks += 1
                true
            }

            setContent {
                CompositionLocalProvider(LocalRaftBackSwipeRegions provides regions) {
                    RaftTakeBackSwipe(
                        enabled =
                            raftArtifactViewerTakesBackSwipe(
                                inColumn = false,
                                overlayTakesBack = backIntercept.takesBack,
                                canGoBackInPage = systemBack.canGoBackInPage,
                            ),
                    ) {
                        backIntercept.onBack {
                            if (!systemBack.goBackInPage()) closes += 1
                        }
                    }
                }
            }
            waitForIdle()

            // 1. Anchored on the Feed opened from Artifacts list: native edge swipe pops the page.
            runOnIdle { systemBack.onHistory(bodyOwner, historyIndex = 1, sessionEntry = true) }
            waitForIdle()
            assertFalse(regions.takeBackSwipe())

            // 2. Multi-hop in-page navigation (Feed -> B -> C): two edge swipes step C -> B -> Feed.
            runOnIdle {
                systemBack.onHistory(bodyOwner, historyIndex = 2, sessionEntry = true)
                systemBack.onHistory(bodyOwner, historyIndex = 3, sessionEntry = true)
            }
            waitForIdle()
            assertTrue(regions.takeBackSwipe())
            assertEquals(1, historyBacks)
            assertEquals(0, closes)

            waitForIdle()
            assertTrue(regions.takeBackSwipe())
            assertEquals(2, historyBacks)
            assertEquals(0, closes)

            // 3. Back on Feed's anchor entry: edge swipe releases to native interactive pop.
            waitForIdle()
            assertFalse(regions.takeBackSwipe())

            // 4. Overlay open on Artifact B: handled=true keeps B; handled=false falls through to B -> Feed.
            runOnIdle {
                systemBack.onHistory(bodyOwner, historyIndex = 2, sessionEntry = true)
                backIntercept.onHostMessage(interceptOwner, RAFT_HOST_EVENT_BACK_INTERCEPT, JSONObject("""{"active":true}"""))
            }
            waitForIdle()
            assertTrue(regions.takeBackSwipe())
            assertEquals(1, overlayAsks)
            assertEquals(2, historyBacks)
            runOnIdle {
                backIntercept.onHostMessage(interceptOwner, RAFT_HOST_EVENT_BACK_RESULT, JSONObject("""{"id":"b-1","handled":true}"""))
            }
            waitForIdle()
            assertTrue(regions.takeBackSwipe())
            assertEquals(2, overlayAsks)
            runOnIdle {
                backIntercept.onHostMessage(interceptOwner, RAFT_HOST_EVENT_BACK_RESULT, JSONObject("""{"id":"b-2","handled":false}"""))
                backIntercept.onHostMessage(interceptOwner, RAFT_HOST_EVENT_BACK_INTERCEPT, JSONObject("""{"active":false}"""))
            }
            waitForIdle()
            assertEquals(3, historyBacks)
            assertEquals(0, closes)
            assertFalse(regions.takeBackSwipe())
        }

    @Test
    fun inColumnViewerNeverTakesEdgeSwipeEvenWithInPageHistoryAndOverlay() =
        runRobolectricComposeUiTest {
            val regions = RaftBackSwipeRegions()
            val systemBack = RaftArtifactViewerSystemBack()
            val bodyOwner = Any()
            var backs = 0
            val backIntercept =
                RaftArtifactViewerBackIntercept(
                    supported = true,
                    timer = { _, _ -> ({}) },
                    newId = { "b-1" },
                )
            val interceptOwner = Any()
            backIntercept.attach(interceptOwner)
            backIntercept.update(interceptOwner) { true }
            systemBack.attach(bodyOwner)
            systemBack.update(bodyOwner, pageReady = true) { true }

            setContent {
                CompositionLocalProvider(LocalRaftBackSwipeRegions provides regions) {
                    RaftTakeBackSwipe(
                        enabled =
                            raftArtifactViewerTakesBackSwipe(
                                inColumn = true,
                                overlayTakesBack = backIntercept.takesBack,
                                canGoBackInPage = systemBack.canGoBackInPage,
                            ),
                    ) {
                        backs += 1
                    }
                }
            }
            runOnIdle {
                systemBack.onHistory(bodyOwner, historyIndex = 1, sessionEntry = true)
                systemBack.onHistory(bodyOwner, historyIndex = 2, sessionEntry = true)
                backIntercept.onHostMessage(interceptOwner, RAFT_HOST_EVENT_BACK_INTERCEPT, JSONObject("""{"active":true}"""))
            }
            waitForIdle()
            assertFalse(regions.takeBackSwipe())
            assertEquals(0, backs)
        }
}
