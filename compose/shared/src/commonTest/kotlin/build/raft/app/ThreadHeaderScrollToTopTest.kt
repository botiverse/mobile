package build.raft.app

import build.raft.app.shell.AppShellScrollToTopRequestFence
import build.raft.app.thread.RaftThreadTab
import build.raft.app.thread.consumeThreadHeaderScrollToTopRequest
import build.raft.app.thread.shouldEnableStatusBarScrollToTop
import build.raft.app.thread.threadHeaderScrollToTopEnabled
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThreadHeaderScrollToTopTest {

    @Test
    fun headerScrollToTopOnlyEnabledForReplyThreadChatTab() {
        assertTrue(threadHeaderScrollToTopEnabled(RaftThreadSurfaceKind.ReplyThread, "chat"))
        assertTrue(threadHeaderScrollToTopEnabled(RaftThreadSurfaceKind.ReplyThread, " Chat "))
        assertFalse(threadHeaderScrollToTopEnabled(" Thread ", "chat"))
        assertFalse(threadHeaderScrollToTopEnabled(RaftThreadSurfaceKind.Channel, "chat"))
        assertFalse(threadHeaderScrollToTopEnabled(RaftThreadSurfaceKind.DirectMessage, "chat"))
        assertFalse(threadHeaderScrollToTopEnabled(RaftThreadSurfaceKind.ReplyThread, "tasks"))
        assertFalse(threadHeaderScrollToTopEnabled(RaftThreadSurfaceKind.ReplyThread, "files"))
        assertFalse(threadHeaderScrollToTopEnabled(RaftThreadSurfaceKind.ReplyThread, null))
        assertFalse(threadHeaderScrollToTopEnabled(null, "chat"))
    }

    @Test
    fun headerScrollToTopRequestRunsOnceAcrossThreadPagination() {
        val fence = AppShellScrollToTopRequestFence(initialRequest = 1)

        assertFalse(consumeThreadHeaderScrollToTopRequest(request = 2, lazyItemCount = 0, fence = fence))
        assertTrue(consumeThreadHeaderScrollToTopRequest(request = 2, lazyItemCount = 1, fence = fence))
        assertFalse(consumeThreadHeaderScrollToTopRequest(request = 2, lazyItemCount = 51, fence = fence))
        assertFalse(consumeThreadHeaderScrollToTopRequest(request = 2, lazyItemCount = 101, fence = fence))
        assertTrue(consumeThreadHeaderScrollToTopRequest(request = 3, lazyItemCount = 101, fence = fence))
        assertFalse(consumeThreadHeaderScrollToTopRequest(request = 3, lazyItemCount = 151, fence = fence))
    }

    @Test
    fun statusBarScrollToTopEnabledForOpenConversationUnlessCoveredOrBlocked() {
        assertTrue(
            shouldEnableStatusBarScrollToTop(
                routeActive = true,
                sideCardsEnabled = false,
                sideCardsCovering = false,
                selectedTab = RaftThreadTab.Chat,
                activeModal = null,
                renderEarlyLoadingShell = false,
                renderAccessRetry = false,
                timelineStatus = "content",
            )
        )
        // Side cards enabled and beside (tablet) keeps conversation scroll-to-top active.
        assertTrue(
            shouldEnableStatusBarScrollToTop(
                routeActive = true,
                sideCardsEnabled = true,
                sideCardsCovering = false,
                selectedTab = RaftThreadTab.Tasks,
                activeModal = null,
                renderEarlyLoadingShell = false,
                renderAccessRetry = false,
                timelineStatus = "content",
            )
        )
        // Side cards covering the conversation on a phone suppresses scroll-to-top.
        assertFalse(
            shouldEnableStatusBarScrollToTop(
                routeActive = true,
                sideCardsEnabled = true,
                sideCardsCovering = true,
                selectedTab = RaftThreadTab.Chat,
                activeModal = null,
                renderEarlyLoadingShell = false,
                renderAccessRetry = false,
                timelineStatus = "content",
            )
        )
        // Legacy non-Chat tabs (Tasks/Files) suppress scroll-to-top.
        assertFalse(
            shouldEnableStatusBarScrollToTop(
                routeActive = true,
                sideCardsEnabled = false,
                sideCardsCovering = false,
                selectedTab = RaftThreadTab.Tasks,
                activeModal = null,
                renderEarlyLoadingShell = false,
                renderAccessRetry = false,
                timelineStatus = "content",
            )
        )
        assertFalse(
            shouldEnableStatusBarScrollToTop(
                routeActive = true,
                sideCardsEnabled = false,
                sideCardsCovering = false,
                selectedTab = RaftThreadTab.Files,
                activeModal = null,
                renderEarlyLoadingShell = false,
                renderAccessRetry = false,
                timelineStatus = "content",
            )
        )
        // Inactive route, modals, loading shell, access retry, error, and no_permission suppress it.
        assertFalse(
            shouldEnableStatusBarScrollToTop(
                routeActive = false,
                sideCardsEnabled = false,
                sideCardsCovering = false,
                selectedTab = RaftThreadTab.Chat,
                activeModal = null,
                renderEarlyLoadingShell = false,
                renderAccessRetry = false,
                timelineStatus = "content",
            )
        )
        assertFalse(
            shouldEnableStatusBarScrollToTop(
                routeActive = true,
                sideCardsEnabled = false,
                sideCardsCovering = false,
                selectedTab = RaftThreadTab.Chat,
                activeModal = "settings",
                renderEarlyLoadingShell = false,
                renderAccessRetry = false,
                timelineStatus = "content",
            )
        )
        assertFalse(
            shouldEnableStatusBarScrollToTop(
                routeActive = true,
                sideCardsEnabled = false,
                sideCardsCovering = false,
                selectedTab = RaftThreadTab.Chat,
                activeModal = null,
                renderEarlyLoadingShell = true,
                renderAccessRetry = false,
                timelineStatus = "loading",
            )
        )
        assertFalse(
            shouldEnableStatusBarScrollToTop(
                routeActive = true,
                sideCardsEnabled = false,
                sideCardsCovering = false,
                selectedTab = RaftThreadTab.Chat,
                activeModal = null,
                renderEarlyLoadingShell = false,
                renderAccessRetry = true,
                timelineStatus = "content",
            )
        )
        assertFalse(
            shouldEnableStatusBarScrollToTop(
                routeActive = true,
                sideCardsEnabled = false,
                sideCardsCovering = false,
                selectedTab = RaftThreadTab.Chat,
                activeModal = null,
                renderEarlyLoadingShell = false,
                renderAccessRetry = false,
                timelineStatus = "error",
            )
        )
        assertFalse(
            shouldEnableStatusBarScrollToTop(
                routeActive = true,
                sideCardsEnabled = false,
                sideCardsCovering = false,
                selectedTab = RaftThreadTab.Chat,
                activeModal = null,
                renderEarlyLoadingShell = false,
                renderAccessRetry = false,
                timelineStatus = "no_permission",
            )
        )
    }
}
