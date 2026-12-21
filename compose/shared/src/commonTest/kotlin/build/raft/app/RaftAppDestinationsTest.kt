package build.raft.app

import build.raft.app.shell.RaftAppDestination
import build.raft.app.shell.RaftMoreAttention
import build.raft.app.shell.RaftNavBadgeInputs
import build.raft.app.shell.RaftNavPresentation
import build.raft.app.shell.RaftNavRoute
import build.raft.app.shell.raftNavItems
import build.raft.app.shell.raftNavNativeBadgeCount
import build.raft.app.shell.raftNavPresentation
import build.raft.app.shell.raftNavShowsBadge
import build.raft.app.shell.raftNavShowsOttie
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** One navigation model for every platform (artin, #proj-mobile 10-30): RaftAppDestinations.kt. */
class RaftAppDestinationsTest {
    @Test
    fun idsAreStableAndUnique() {
        // The ids are the persisted shell tab keys and the future Nav3 back-stack keys.
        assertEquals(
            mapOf(
                RaftAppDestination.Chat to "home",
                RaftAppDestination.Activity to "activity",
                RaftAppDestination.Tasks to "tasks",
                RaftAppDestination.Search to "search",
                RaftAppDestination.Artifacts to "artifacts",
                RaftAppDestination.Members to "members",
                RaftAppDestination.Computers to "computers",
                RaftAppDestination.Apps to "apps",
                RaftAppDestination.Assistant to "assistant",
                RaftAppDestination.Server to "more",
                RaftAppDestination.Help to "help",
                RaftAppDestination.Settings to "settings",
            ),
            RaftAppDestination.entries.associateWith { it.id },
        )
        RaftAppDestination.entries.forEach { assertEquals(it, RaftAppDestination.fromId(it.id)) }
    }

    @Test
    fun theWindowWidthPicksThePresentation() {
        assertEquals(RaftNavPresentation.PhoneBar, raftNavPresentation(navRailActive = false))
        assertEquals(RaftNavPresentation.Rail, raftNavPresentation(navRailActive = true))
        assertEquals(
            listOf("home", "activity", "tasks", "artifacts", "members", "computers", "apps", "assistant"),
            RaftNavPresentation.Rail.destinations.map { it.id },
        )
        assertEquals(listOf("help", "settings"), RaftNavPresentation.Rail.footer.map { it.id })
        // web OttieRailAvatar: the rail's Assistant is Ottie's face, nothing else is.
        assertEquals(listOf("assistant"), RaftAppDestination.entries.map { it.id }.filter { raftNavShowsOttie(RaftNavPresentation.Rail, it) })
    }

    @Test
    fun eachDestinationHasOneBadgeSource() {
        val all =
            RaftNavBadgeInputs(
                activityUnreadCount = 4,
                moreAttention = RaftMoreAttention.entries.toSet(),
                tasksUnread = true,
                chatUnread = true,
            )
        val litOnRail = RaftAppDestination.entries.filter { raftNavShowsBadge(it, all, selected = false, RaftNavPresentation.Rail) }
        assertEquals(
            listOf(
                RaftAppDestination.Chat,
                RaftAppDestination.Activity,
                RaftAppDestination.Tasks,
                RaftAppDestination.Computers,
                RaftAppDestination.Apps,
                RaftAppDestination.Server,
                RaftAppDestination.Settings,
            ),
            litOnRail,
        )
        // Phone bottom bar (web MobileNav) never dots Home even when chatUnread is true.
        assertFalse(raftNavShowsBadge(RaftAppDestination.Chat, all, selected = false, RaftNavPresentation.PhoneBar))
        // Selected never shows its dot.
        RaftAppDestination.entries.forEach { assertFalse(raftNavShowsBadge(it, all, selected = true), it.name) }
        // Only Activity has a count for the iOS system bar.
        assertEquals(4, raftNavNativeBadgeCount(RaftAppDestination.Activity, all, selected = false))
        assertEquals(0, raftNavNativeBadgeCount(RaftAppDestination.Chat, all, selected = false))
        assertEquals(0, raftNavNativeBadgeCount(RaftAppDestination.Computers, all, selected = false))
    }

    @Test
    fun routesSayWhatATapDoes() {
        assertEquals(
            setOf(RaftAppDestination.Artifacts, RaftAppDestination.Computers, RaftAppDestination.Apps, RaftAppDestination.Assistant),
            RaftAppDestination.entries.filter { it.route == RaftNavRoute.Page }.toSet(),
        )
        assertEquals(RaftNavRoute.Menu, RaftAppDestination.Help.route)
        assertEquals(RaftNavRoute.ServerPanel, RaftAppDestination.Server.route)
        // A page entry is selected only while it is the selection (the wide rail's inline page,
        // artin 11-01), a menu only while open.
        val items =
            raftNavItems(RaftNavPresentation.Rail, listOf("computers", "help"), selectedKey = "home", labelFor = { it }, menuOpen = true)
        assertEquals(listOf(false, true), items.map { it.selected })
        assertEquals(
            listOf(true, false),
            raftNavItems(RaftNavPresentation.Rail, listOf("computers", "help"), selectedKey = "computers", labelFor = { it }).map { it.selected },
        )
        assertTrue(items.none { it.attentionDot })
    }
}
