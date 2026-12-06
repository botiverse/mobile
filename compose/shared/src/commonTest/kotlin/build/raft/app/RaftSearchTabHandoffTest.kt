package build.raft.app

import build.raft.app.base.BasePager
import build.raft.app.cmp.host.BridgeWireHostCapabilities
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.shell.AppShellSearchHandoffTarget
import build.raft.app.shell.appShellSearchHandoffTarget
import kotlinx.serialization.json.JsonObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class RaftSearchTabHandoffTest {
    private val pop = RaftSearchTabHandoffRole.PopToShell
    private val shell = RaftSearchTabHandoffRole.Shell

    @AfterTest
    fun clearGlobalHandoff() {
        RaftSearchTabHandoff.consume()
    }

    @Test
    fun savedThenDmThenSearchAllPopsEveryPageBackToTheShell() {
        // shell -> Saved -> DM -> in-channel search -> Search all
        val handoff = RaftSearchTabHandoffState(TestTimeSource())
        assertTrue(handoff.request("  figma  ", shellAlive = true))
        // The search page closed itself; the DM page reappears and closes.
        assertEquals(RaftSearchTabHandoffAction.ClosePage, handoff.onPageAppeared(pop, isInitialAppearance = false))
        // Saved (not a thread page) reappears and closes too, so the user does not land there.
        assertEquals(RaftSearchTabHandoffAction.ClosePage, handoff.onPageAppeared(pop, isInitialAppearance = false))
        // The shell reappears and takes the query exactly once.
        assertEquals(RaftSearchTabHandoffAction.Consume, handoff.onPageAppeared(shell, isInitialAppearance = false))
        assertEquals("figma", handoff.consume()?.query)
        assertNull(handoff.consume())
        // Later the shell reappearing, or another page, does nothing.
        assertEquals(RaftSearchTabHandoffAction.None, handoff.onPageAppeared(shell, isInitialAppearance = false))
        assertEquals(RaftSearchTabHandoffAction.None, handoff.onPageAppeared(pop, isInitialAppearance = false))
    }

    @Test
    fun aNewlyOpenedPageNeverClosesItself() {
        val handoff = RaftSearchTabHandoffState(TestTimeSource())
        handoff.request("q", shellAlive = true)
        assertEquals(RaftSearchTabHandoffAction.None, handoff.onPageAppeared(pop, isInitialAppearance = true))
        assertEquals(RaftSearchTabHandoffAction.None, handoff.onPageAppeared(RaftSearchTabHandoffRole.Ignore, isInitialAppearance = false))
    }

    @Test
    fun noStaleRequestAfterFiveSeconds() {
        val time = TestTimeSource()
        val handoff = RaftSearchTabHandoffState(time, maxAgeMillis = 5_000L)
        handoff.request("q", shellAlive = true)
        time += 6.seconds
        assertFalse(handoff.hasPending)
        assertEquals(RaftSearchTabHandoffAction.None, handoff.onPageAppeared(pop, isInitialAppearance = false))
        assertEquals(RaftSearchTabHandoffAction.None, handoff.onPageAppeared(shell, isInitialAppearance = false))
        assertNull(handoff.consume())
    }

    @Test
    fun theWideRailShowsTheQueryInItsInlineSearch() {
        assertEquals(AppShellSearchHandoffTarget.RailInlineSearch, appShellSearchHandoffTarget(navRailActive = true))
        assertEquals(AppShellSearchHandoffTarget.SearchTab, appShellSearchHandoffTarget(navRailActive = false))
    }

    @Test
    fun hostReappearEventPopsStackedPageOnceAndDeliversQueryToShellWithoutComposePageDidAppear() {
        val transport = HostBridgeTransport { _, _, _ -> }
        val capabilities = BridgeWireHostCapabilities(transport)
        var threadCloseCount = 0
        val threadNavigator =
            object : RaftCmpNavigator {
                override fun openPage(pageName: String, pageData: JsonObject) = Unit
                override fun closePage() {
                    threadCloseCount += 1
                }
            }
        val threadPager = object : BasePager() {}
        threadPager.pagerId = "handoff-thread"
        threadPager.pageData = PageData(JSONObject())
        threadPager.host = RaftCmpHost(capabilities, threadNavigator, bridgeTransport = transport)
        // Initial appearance via Compose pageDidAppear.
        threadPager.onReceivePagerEvent(Pager.PAGER_EVENT_DID_APPEAR, JSONObject())

        var embeddedCloseCount = 0
        val embeddedNavigator =
            object : RaftCmpNavigator {
                override fun openPage(pageName: String, pageData: JsonObject) = Unit
                override fun closePage() {
                    embeddedCloseCount += 1
                }
            }
        val embeddedPager = object : BasePager() {}
        embeddedPager.pagerId = "handoff-embedded"
        embeddedPager.pageData = PageData(JSONObject().apply { put(RAFT_EMBEDDED_CHILD_PAGE_PARAM, true) })
        embeddedPager.host = RaftCmpHost(capabilities, embeddedNavigator, bridgeTransport = transport)

        val received = mutableListOf<RaftSearchTabQueryRequest>()
        val shellPager =
            object : BasePager() {
                override val raftSearchTabHandoffRole: RaftSearchTabHandoffRole
                    get() = RaftSearchTabHandoffRole.Shell

                override fun onRaftSearchTabHandoff(request: RaftSearchTabQueryRequest) {
                    received += request
                }
            }
        shellPager.pagerId = "handoff-shell"
        shellPager.pageData = PageData(JSONObject())
        shellPager.host = RaftCmpHost(capabilities, threadNavigator, bridgeTransport = transport)
        shellPager.onReceivePagerEvent(Pager.PAGER_EVENT_DID_APPEAR, JSONObject())

        assertTrue(RaftSearchTabHandoff.request("  测试搜索  ", shellAlive = true))

        // Embedded child pages never act on host reappear.
        embeddedPager.onReceivePagerEvent(RAFT_HOST_PAGE_DID_REAPPEAR_PAGER_EVENT, JSONObject())
        assertEquals(0, embeddedCloseCount)

        // iOS native pop back to the channel fires slockHostPageDidReappear even if Compose
        // pageDidAppear never follows: thread closes once, and a later Compose pageDidAppear for
        // the same handoff nonce does not call closePage a second time.
        threadPager.onReceivePagerEvent(RAFT_HOST_PAGE_DID_REAPPEAR_PAGER_EVENT, JSONObject())
        threadPager.onReceivePagerEvent(Pager.PAGER_EVENT_DID_APPEAR, JSONObject())
        assertEquals(1, threadCloseCount)

        // iOS native pop back to the shell fires slockHostPageDidReappear: shell consumes once,
        // and any trailing Compose pageDidAppear is a no-op.
        shellPager.onReceivePagerEvent(RAFT_HOST_PAGE_DID_REAPPEAR_PAGER_EVENT, JSONObject())
        shellPager.onReceivePagerEvent(Pager.PAGER_EVENT_DID_APPEAR, JSONObject())
        assertEquals(listOf("测试搜索"), received.map { it.query })
        assertFalse(RaftSearchTabHandoff.hasPending)
    }
}
