package build.raft.app.nav

import build.raft.app.HomeDestinationActivity
import build.raft.app.HomeDestinationDrafts
import build.raft.app.HomeDestinationSaved
import build.raft.app.HomeDestinationSearch
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.WireThreadLaunchPayload
import build.raft.app.parseRaftJsonObjectOrNull
import build.raft.app.settings.AppShellInitialTabKey
import build.raft.app.settings.AppShellRailAppsKey
import build.raft.app.settings.AppShellRailArtifactsKey
import build.raft.app.settings.AppShellRailAssistantKey
import build.raft.app.settings.AppShellRailComputersKey
import build.raft.app.settings.AppShellRailDraftsKey
import build.raft.app.settings.AppShellRailSavedKey
import build.raft.app.settings.AppShellRailSearchKey
import build.raft.app.settings.HOME_ACTIVITY_PAGE
import build.raft.app.shell.RAFT_APP_SHELL_SERVER_PAGE
import build.raft.app.shell.RAFT_APP_SHELL_SERVER_PAGE_TAB
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.threadLaunchPageData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * nav_transition_frames sessions: one start and one end per push, pop and predictive back gesture,
 * page names and optional allowlisted conversation surfaces only (RaftStackTransitionTracker, fed
 * by RaftMobilePageStackDisplay).
 */
class RaftStackTransitionTrackerTest {
    private class Recorder : RaftStackTransitionListener {
        val events = mutableListOf<String>()

        override fun onTransitionStarted(
            kind: RaftStackTransitionKind,
            fromPage: String,
            toPage: String,
            fromSurface: String?,
            toSurface: String?,
        ) {
            val surfaceSuffix =
                if (fromSurface != null || toSurface != null) {
                    " [${fromSurface.orEmpty()}>${toSurface.orEmpty()}]"
                } else {
                    ""
                }
            events += "start ${kind.wire} $fromPage>$toPage$surfaceSuffix"
        }

        override fun onTransitionEnded(outcome: RaftStackTransitionOutcome) {
            events += "end ${outcome.wire}"
        }
    }

    private val recorder = Recorder()
    private val tracker = RaftStackTransitionTracker(recorder).apply { onStack(listOf(SHELL)) }

    @Test fun `a push and a pop each settle as completed with page names only`() {
        tracker.onStack(listOf(SHELL, ABOUT))
        tracker.onBackPreview(SHELL) // the covered shell scene leaving: not a gesture
        tracker.onSettled(ABOUT)
        tracker.onStack(listOf(SHELL))
        tracker.onSettled(SHELL)
        assertEquals(
            listOf(
                "start push compose_slock_app_shell>compose_settings_native_detail",
                "end completed",
                "start pop compose_settings_native_detail>compose_slock_app_shell",
                "end completed",
            ),
            recorder.events,
        )
    }

    @Test fun `a predictive back gesture let go on its page is cancelled`() {
        tracker.onStack(listOf(SHELL, ABOUT))
        tracker.onSettled(ABOUT)
        recorder.events.clear()
        tracker.onBackPreview(ABOUT)
        tracker.onBackPreview(ABOUT) // the same preview again: still one gesture
        tracker.onSettled(ABOUT)
        assertEquals(listOf("start predictive_back compose_settings_native_detail>compose_slock_app_shell", "end cancelled"), recorder.events)
    }

    @Test fun `a predictive back gesture released ends when the page below settles`() {
        tracker.onStack(listOf(SHELL, ABOUT))
        tracker.onSettled(ABOUT)
        recorder.events.clear()
        tracker.onBackPreview(ABOUT)
        tracker.onStack(listOf(SHELL)) // the gesture completed: the stack popped
        assertEquals(listOf("start predictive_back compose_settings_native_detail>compose_slock_app_shell"), recorder.events)
        tracker.onSettled(SHELL)
        assertEquals("end completed", recorder.events.last())
        assertEquals(2, recorder.events.size)
    }

    @Test fun `a change before the motion settles interrupts the open transition`() {
        tracker.onStack(listOf(SHELL, ABOUT))
        tracker.onStack(listOf(SHELL, ABOUT, CHAT))
        tracker.onSettled(ABOUT) // a stale settle of a page no longer on top: ignored
        tracker.onSettled(CHAT)
        assertEquals(
            listOf(
                "start push compose_slock_app_shell>compose_settings_native_detail",
                "end interrupted",
                "start push compose_settings_native_detail>compose_thread",
                "end completed",
            ),
            recorder.events,
        )
    }

    @Test fun `the root page alone or an unchanged top page starts nothing`() {
        tracker.onBackPreview(SHELL) // the root page alone: nothing to go back to
        tracker.onSettled(SHELL)
        assertEquals(emptyList<String>(), recorder.events)
        tracker.onStack(listOf(SHELL, CHAT, ABOUT))
        tracker.onSettled(ABOUT)
        recorder.events.clear()
        // The page under the top one closed (the top unchanged): no motion on screen.
        tracker.onStack(listOf(SHELL, ABOUT))
        assertEquals(emptyList<String>(), recorder.events)
    }

    @Test fun `push pop and predictive back propagate conversation surfaces across stack changes`() {
        tracker.onStack(listOf(SHELL, CHAT), mapOf(CHAT to "channel"))
        tracker.onSettled(CHAT)
        tracker.onStack(listOf(SHELL, CHAT, REPLY), mapOf(CHAT to "channel", REPLY to "reply_thread"))
        tracker.onSettled(REPLY)
        tracker.onBackPreview(REPLY)
        tracker.onStack(listOf(SHELL, CHAT), mapOf(CHAT to "channel"))
        tracker.onSettled(CHAT)
        tracker.onStack(listOf(SHELL, CHAT, TASK), mapOf(CHAT to "channel", TASK to "task_conversation"))
        tracker.onSettled(TASK)
        tracker.onStack(listOf(SHELL, CHAT), mapOf(CHAT to "channel"))
        tracker.onSettled(CHAT)
        assertEquals(
            listOf(
                "start push compose_slock_app_shell>compose_thread [>channel]",
                "end completed",
                "start push compose_thread>compose_thread [channel>reply_thread]",
                "end completed",
                "start predictive_back compose_thread>compose_thread [reply_thread>channel]",
                "end completed",
                "start push compose_thread>compose_thread [channel>task_conversation]",
                "end completed",
                "start pop compose_thread>compose_thread [task_conversation>channel]",
                "end completed",
            ),
            recorder.events,
        )
    }

    @Test fun `raftPageTraceSurfaceOf classifies thread launch payloads and returns null for other pages`() {
        fun pageDataOf(payload: WireThreadLaunchPayload): JsonObject =
            parseRaftJsonObjectOrNull(threadLaunchPageData(payload).toString())!!

        assertEquals(
            "channel",
            raftPageTraceSurfaceOf(
                THREAD_PAGE,
                pageDataOf(WireThreadLaunchPayload(surfaceKind = RaftThreadSurfaceKind.Channel, channelKind = "public", threadId = "ch-1")),
            ),
        )
        assertEquals(
            "channel",
            raftPageTraceSurfaceOf(
                THREAD_PAGE,
                pageDataOf(WireThreadLaunchPayload(surfaceKind = RaftThreadSurfaceKind.Channel, channelKind = "joint", threadId = "ch-2")),
            ),
        )
        assertEquals(
            "dm",
            raftPageTraceSurfaceOf(
                THREAD_PAGE,
                pageDataOf(WireThreadLaunchPayload(surfaceKind = RaftThreadSurfaceKind.DirectMessage, threadId = "dm-1")),
            ),
        )
        assertEquals(
            "reply_thread",
            raftPageTraceSurfaceOf(
                THREAD_PAGE,
                pageDataOf(
                    WireThreadLaunchPayload(
                        surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                        parentChannelId = "ch-1",
                        parentMessageId = "msg-1",
                        parentSurfaceKind = RaftThreadSurfaceKind.Channel,
                    ),
                ),
            ),
        )
        assertEquals(
            "task_conversation",
            raftPageTraceSurfaceOf(
                THREAD_PAGE,
                pageDataOf(WireThreadLaunchPayload(surfaceKind = RaftThreadSurfaceKind.Channel, channelKind = "task", threadId = "task-ch-1")),
            ),
        )
        assertEquals(
            "other",
            raftPageTraceSurfaceOf(
                THREAD_PAGE,
                pageDataOf(WireThreadLaunchPayload(surfaceKind = "inbox", threadId = "inbox-1")),
            ),
        )
        assertEquals(
            "other",
            raftPageTraceSurfaceOf(
                THREAD_PAGE,
                pageDataOf(WireThreadLaunchPayload(surfaceKind = "system", threadId = "sys-1")),
            ),
        )
        assertNull(raftPageTraceSurfaceOf(THREAD_PAGE, JsonObject(mapOf("payload" to JsonPrimitive("{}")))))
        assertNull(raftPageTraceSurfaceOf(THREAD_PAGE, JsonObject(mapOf("payload" to JsonPrimitive("not-json")))))
        assertNull(raftPageTraceSurfaceOf("compose_slock_app_shell", JsonObject(emptyMap())))
        assertNull(raftPageTraceSurfaceOf(THREAD_PAGE, JsonObject(emptyMap())))
    }

    @Test fun `interrupted replace and clear to shell root transitions preserve surfaces`() {
        tracker.onStack(listOf(SHELL, CHAT), mapOf(CHAT to "channel"))
        // Interrupted push before CHAT settles: CHAT -> REPLY
        tracker.onStack(listOf(SHELL, CHAT, REPLY), mapOf(CHAT to "channel", REPLY to "reply_thread"))
        tracker.onSettled(REPLY)
        // Replace current page: REPLY -> TASK at same depth
        tracker.onStack(listOf(SHELL, CHAT, TASK), mapOf(CHAT to "channel", TASK to "task_conversation"))
        tracker.onSettled(TASK)
        // Clear to shell root: TASK -> SHELL
        tracker.onStack(listOf(SHELL), emptyMap())
        tracker.onSettled(SHELL)
        assertEquals(
            listOf(
                "start push compose_slock_app_shell>compose_thread [>channel]",
                "end interrupted",
                "start push compose_thread>compose_thread [channel>reply_thread]",
                "end completed",
                "start push compose_thread>compose_thread [reply_thread>task_conversation]",
                "end completed",
                "start pop compose_thread>compose_slock_app_shell [task_conversation>]",
                "end completed",
            ),
            recorder.events,
        )
    }

    @Test fun `in-place shell tab switches update fromSurface on push and toSurface on predictive back and pop`() {
        var liveRootSurface: String? = "home"
        val liveTracker =
            RaftStackTransitionTracker(
                listener = recorder,
                liveSurfaceForKey = { key -> if (key == SHELL) liveRootSurface else null },
            )
        liveTracker.onStack(listOf(SHELL), mapOf(SHELL to liveRootSurface))

        // User switches shell tab from home -> tasks without changing the stack keys.
        liveRootSurface = "tasks"
        // Push a task conversation from tasks tab: surfacesByKey carries the live shell surface.
        liveTracker.onStack(listOf(SHELL, TASK), mapOf(SHELL to liveRootSurface, TASK to "task_conversation"))
        liveTracker.onSettled(TASK)

        // Underlying shell tab changes while covered (e.g., programmatic tab switch -> activity).
        liveRootSurface = "activity"
        liveTracker.onBackPreview(TASK)
        liveTracker.onStack(listOf(SHELL), mapOf(SHELL to liveRootSurface))
        liveTracker.onSettled(SHELL)

        // Direct pop from a channel pushed off home tab.
        liveRootSurface = "home"
        liveTracker.onStack(listOf(SHELL, CHAT), mapOf(SHELL to liveRootSurface, CHAT to "channel"))
        liveTracker.onSettled(CHAT)
        liveTracker.onStack(listOf(SHELL), mapOf(SHELL to liveRootSurface))
        liveTracker.onSettled(SHELL)

        assertEquals(
            listOf(
                "start push compose_slock_app_shell>compose_thread [tasks>task_conversation]",
                "end completed",
                "start predictive_back compose_thread>compose_slock_app_shell [task_conversation>activity]",
                "end completed",
                "start push compose_slock_app_shell>compose_thread [home>channel]",
                "end completed",
                "start pop compose_thread>compose_slock_app_shell [channel>home]",
                "end completed",
            ),
            recorder.events,
        )
    }

    @Test fun `appShellTraceSurfaceOf and server stack page classify all allowlisted shell destinations`() {
        assertEquals("home", appShellTraceSurfaceOf(selectedTab = "home"))
        assertEquals("activity", appShellTraceSurfaceOf(selectedTab = "activity"))
        assertEquals("activity", appShellTraceSurfaceOf(selectedTab = "inbox"))
        assertEquals("activity", appShellTraceSurfaceOf(selectedTab = HOME_ACTIVITY_PAGE))
        assertEquals("tasks", appShellTraceSurfaceOf(selectedTab = "tasks"))
        assertEquals("search", appShellTraceSurfaceOf(selectedTab = "search"))
        assertEquals("artifacts", appShellTraceSurfaceOf(selectedTab = "artifacts"))
        assertEquals("members", appShellTraceSurfaceOf(selectedTab = "members"))
        assertEquals("computers", appShellTraceSurfaceOf(selectedTab = "computers"))
        assertEquals("apps", appShellTraceSurfaceOf(selectedTab = "apps"))
        assertEquals("assistant", appShellTraceSurfaceOf(selectedTab = "assistant"))
        assertEquals("more", appShellTraceSurfaceOf(selectedTab = "more"))
        assertEquals("settings", appShellTraceSurfaceOf(selectedTab = "settings"))
        assertEquals("app_tab", appShellTraceSurfaceOf(selectedTab = "app:secret-client-123"))
        assertEquals("other", appShellTraceSurfaceOf(selectedTab = "dms"))
        assertEquals("other", appShellTraceSurfaceOf(selectedTab = "unknown_tab"))
        assertNull(appShellTraceSurfaceOf(selectedTab = null))
        assertNull(appShellTraceSurfaceOf(selectedTab = "  "))

        // Home inline secondary destinations override Home only when selectedTab == "home".
        assertEquals("activity", appShellTraceSurfaceOf(selectedTab = "home", selectedHomeDestination = HomeDestinationActivity))
        assertEquals("saved", appShellTraceSurfaceOf(selectedTab = "home", selectedHomeDestination = HomeDestinationSaved))
        assertEquals("search", appShellTraceSurfaceOf(selectedTab = "home", selectedHomeDestination = HomeDestinationSearch))
        assertEquals("drafts", appShellTraceSurfaceOf(selectedTab = "home", selectedHomeDestination = HomeDestinationDrafts))
        assertEquals("tasks", appShellTraceSurfaceOf(selectedTab = "tasks", selectedHomeDestination = HomeDestinationSaved))

        // Wide-rail inline secondary destinations take precedence over the underlying tab.
        assertEquals("search", appShellTraceSurfaceOf(selectedTab = "home", railInlineSecondaryDestination = AppShellRailSearchKey))
        assertEquals("saved", appShellTraceSurfaceOf(selectedTab = "home", railInlineSecondaryDestination = AppShellRailSavedKey))
        assertEquals("drafts", appShellTraceSurfaceOf(selectedTab = "home", railInlineSecondaryDestination = AppShellRailDraftsKey))
        assertEquals("computers", appShellTraceSurfaceOf(selectedTab = "home", railInlineSecondaryDestination = AppShellRailComputersKey))
        assertEquals("apps", appShellTraceSurfaceOf(selectedTab = "home", railInlineSecondaryDestination = AppShellRailAppsKey))
        assertEquals("artifacts", appShellTraceSurfaceOf(selectedTab = "home", railInlineSecondaryDestination = AppShellRailArtifactsKey))
        assertEquals("assistant", appShellTraceSurfaceOf(selectedTab = "home", railInlineSecondaryDestination = AppShellRailAssistantKey))

        // Visible mobile App tab overlay always reports "app_tab" (never leaks client ID).
        assertEquals(
            "app_tab",
            appShellTraceSurfaceOf(
                selectedTab = "home",
                selectedHomeDestination = HomeDestinationSaved,
                railInlineSecondaryDestination = AppShellRailSearchKey,
                mobileAppTabVisible = true,
            ),
        )

        // Initial seed and pushed server stack pages.
        val rootTab = RaftStackRootTab()
        rootTab.seedFromShellPageData(JsonObject(mapOf(AppShellInitialTabKey to JsonPrimitive("tasks"))))
        assertEquals("tasks", rootTab.tab)
        assertEquals("tasks", rootTab.traceSurface)
        assertEquals("home", appShellInitialTraceSurfaceOf(JsonObject(emptyMap())))
        assertEquals("members", raftPageTraceSurfaceOf(RAFT_APP_SHELL_SERVER_PAGE, JsonObject(mapOf(RAFT_APP_SHELL_SERVER_PAGE_TAB to JsonPrimitive("members")))))
        assertEquals("more", raftPageTraceSurfaceOf(RAFT_APP_SHELL_SERVER_PAGE, JsonObject(mapOf(RAFT_APP_SHELL_SERVER_PAGE_TAB to JsonPrimitive("more")))))
        assertNull(raftPageTraceSurfaceOf(RAFT_APP_SHELL_SERVER_PAGE, JsonObject(mapOf(RAFT_APP_SHELL_SERVER_PAGE_TAB to JsonPrimitive("secret")))))

        // Per-window registry used by multi-controller hosts (iOS).
        RaftAppShellTraceSurfaceRegistry.clearForTests()
        try {
            RaftAppShellTraceSurfaceRegistry.publish("ios:page:1", "tasks")
            assertEquals("tasks", RaftAppShellTraceSurfaceRegistry.surfaceForWindow("ios:page:1"))
            RaftAppShellTraceSurfaceRegistry.publish("ios:page:1", "activity")
            assertEquals("activity", RaftAppShellTraceSurfaceRegistry.surfaceForWindow("ios:page:1"))
            RaftAppShellTraceSurfaceRegistry.forget("ios:page:1")
            assertNull(RaftAppShellTraceSurfaceRegistry.surfaceForWindow("ios:page:1"))
        } finally {
            RaftAppShellTraceSurfaceRegistry.clearForTests()
        }
    }

    private companion object {
        const val SHELL = "compose_slock_app_shell#0"
        const val ABOUT = "compose_settings_native_detail#1"
        const val CHAT = "compose_thread#2"
        const val REPLY = "compose_thread#3"
        const val TASK = "compose_thread#4"
    }
}
