package build.raft.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #proj-mobile:#501, #512: which pull-to-refresh call sites follow `mobile_realtime_pull_refresh_off_v0`.
 * The 11 pages realtime keeps current ask [build.raft.app.components.rememberRaftRealtimePagePullToRefreshMode]
 * at every pull box they draw (keeping rubber-band bounce without spinner and running a 10 s
 * debounced silent sync on release when the flag is on); the 5 pages without realtime (Saved,
 * Feedback list and ticket, a channel's Files, Members › Agents › Usage) never ask, so they keep standard pull-to-refresh
 * with the flag on. A new pull box must be added to one of the two lists (and, if the page has
 * realtime, ask the resolver).
 */
class RaftRealtimePullToRefreshSitesTest {
    @Test
    fun realtimePagesAskTheFlagAndPagesWithoutRealtimeDoNot() {
        val boxes = mutableMapOf<String, Int>()
        val asks = mutableMapOf<String, Int>()
        val root = repositoryFile(AppSourceRoot)
        assertTrue(root.isDirectory, "sources not found at ${root.path}")
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val path = file.relativeTo(root).invariantSeparatorsPath
            if (path.startsWith("components/")) return@forEach
            val text = file.readText()
            val boxCount = PullBox.findAll(text).count()
            if (boxCount > 0) boxes[path] = boxCount
            val askCount = text.split(Resolver).size - 1
            if (askCount > 0) asks[path] = askCount
        }
        assertEquals((Realtime + NoRealtime).toSortedMap(), boxes.toSortedMap(), "pull-to-refresh call sites")
        assertEquals(Realtime.toSortedMap(), asks.toSortedMap(), "call sites that follow the realtime flag")
    }

    private fun repositoryFile(relativePath: String): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        return generateSequence(start) { it.parentFile }
            .map { File(it, relativePath) }
            .firstOrNull { it.exists() }
            ?: File(start, relativePath)
    }

    private companion object {
        const val AppSourceRoot = "compose/shared/src/commonMain/kotlin/build/raft/app"
        const val Resolver = "rememberRaftRealtimePagePullToRefreshMode("
        val PullBox = Regex("""\b(RaftPullToRefresh|RaftStorePullToRefreshBox)\(""")

        /** Path -> pull boxes; every one asks the resolver. */
        val Realtime =
            mapOf(
                "home/RaftHomeComponents.kt" to 1, // Home channel / DM list
                "home/SharedInboxPanel.kt" to 2, // Activity filters (list and its state bodies)
                "activity/ActivityToAnswerList.kt" to 3, // Activity › To answer (failed / empty / list)
                "tasks/SharedTasksPage.kt" to 1, // Tasks tab and a channel's Tasks tab
                "members/MembersList.kt" to 1, // server Members
                "thread/ThreadMembersPage.kt" to 1, // channel Members
                "members/MembersAgentActivityOverview.kt" to 1, // Agent › Activity overview
                "members/MembersAgentActivityWorkers.kt" to 1, // Agent › Workers
                "members/MembersAgentWorkerTimeline.kt" to 1, // Agent › Worker timeline
                "computers/RaftSettingsComputersPage.kt" to 2, // Computers list and a Computer's page
            )

        /** Path -> pull boxes; none asks the resolver. */
        val NoRealtime =
            mapOf(
                "settings/SettingsHomeSaved.kt" to 1, // Saved
                "settings/SettingsFeedbackTicketsPage.kt" to 2, // Feedback list and ticket
                "thread/ThreadFilesContent.kt" to 1, // a channel's Files
                "members/MembersAgentUsageList.kt" to 1, // Members › Agents › Usage (one read per period)
            )
    }
}
