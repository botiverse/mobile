package build.raft.app

import build.raft.app.data.HomeServerDrawerLoadStatus
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.SharedActivityState
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.threadHeaderRefreshIndicatorVisible
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HeaderBackgroundRefreshVisibilityTest {
    @Test
    fun threadHeaderRefreshSpinnerStaysHiddenWhenCachedOrLoadedContentIsDisplayed() {
        val message =
            RaftThreadMessageItem(
                id = "msg-1",
                authorId = "user-1",
                authorName = "Alice",
                body = "Cached message",
            )

        // Cached / loaded conversation content on screen -> background reconcile never spins the header.
        assertFalse(
            threadHeaderRefreshIndicatorVisible(
                RaftThreadScreenPayload(
                    status = "content",
                    backgroundRefreshing = true,
                    messages = listOf(message),
                )
            )
        )
        assertFalse(
            threadHeaderRefreshIndicatorVisible(
                RaftThreadScreenPayload(
                    status = "content",
                    backgroundRefreshing = true,
                )
            )
        )
        // Seeded loading payload with an already-rendered message or origin preview -> silent header.
        assertFalse(
            threadHeaderRefreshIndicatorVisible(
                RaftThreadScreenPayload(
                    status = "loading",
                    backgroundRefreshing = true,
                    messages = listOf(message),
                )
            )
        )
        assertFalse(
            threadHeaderRefreshIndicatorVisible(
                RaftThreadScreenPayload(
                    status = "loading",
                    backgroundRefreshing = true,
                    originMessage = message,
                )
            )
        )
        assertFalse(
            threadHeaderRefreshIndicatorVisible(
                RaftThreadScreenPayload(
                    status = "loading",
                    backgroundRefreshing = true,
                    originPreview = "Seeded thread root",
                )
            )
        )
        // Settled empty conversation (or offline empty stand-in after load failure) -> silent header.
        assertFalse(
            threadHeaderRefreshIndicatorVisible(
                RaftThreadScreenPayload(
                    status = "empty",
                    durableLastKnown = false,
                    backgroundRefreshing = true,
                )
            )
        )
        assertFalse(
            threadHeaderRefreshIndicatorVisible(
                RaftThreadScreenPayload(
                    status = "empty",
                    durableLastKnown = true,
                    mainLoadFailed = true,
                    backgroundRefreshing = true,
                )
            )
        )

        // Genuinely uncached loading state (or unconfirmed durable empty stand-in awaiting first load)
        // with no rendered content on screen still allows the indicator when backgroundRefreshing is true.
        assertTrue(
            threadHeaderRefreshIndicatorVisible(
                RaftThreadScreenPayload(
                    status = "loading",
                    backgroundRefreshing = true,
                )
            )
        )
        assertTrue(
            threadHeaderRefreshIndicatorVisible(
                RaftThreadScreenPayload(
                    status = "empty",
                    durableLastKnown = true,
                    mainLoadFailed = false,
                    backgroundRefreshing = true,
                )
            )
        )
        assertFalse(
            threadHeaderRefreshIndicatorVisible(
                RaftThreadScreenPayload(
                    status = "loading",
                    backgroundRefreshing = false,
                )
            )
        )
    }

    @Test
    fun homeAndDrawerHeaderRefreshSpinnersStayHiddenWhenCachedConversationsAreDisplayed() {
        assertFalse(
            homeHeaderRefreshIndicatorVisible(
                contentRefreshing = true,
                pullRefreshing = false,
                hasDisplayedContent = true,
            )
        )
        assertTrue(
            homeHeaderRefreshIndicatorVisible(
                contentRefreshing = true,
                pullRefreshing = false,
                hasDisplayedContent = false,
            )
        )
        assertFalse(
            homeHeaderRefreshIndicatorVisible(
                contentRefreshing = true,
                pullRefreshing = true,
                hasDisplayedContent = false,
            )
        )

        assertFalse(
            homeServerDrawerHeaderSpinning(
                status = HomeServerDrawerLoadStatus.Refreshing,
                hasCachedConversations = true,
            )
        )
        assertTrue(
            homeServerDrawerHeaderSpinning(
                status = HomeServerDrawerLoadStatus.Loading,
                hasCachedConversations = false,
            )
        )
    }

    @Test
    fun activityHeaderRefreshSpinnerStaysHiddenWhenActiveFilterSnapshotIsDisplayed() {
        val snapshot =
            InboxSnapshot(
                server = ServerSummary(ServerId("srv-1"), "Raft"),
                items =
                    listOf(
                        InboxItem(
                            key = "channel:general",
                            kind = InboxItemKind.Channel,
                            channelId = ChannelId("general"),
                            channelName = "general",
                            channelKind = ConversationKind.Channel,
                            unreadCount = 1,
                        )
                    ),
                totalCount = 1,
                totalUnreadCount = 1,
            )
        val cachedState =
            SharedActivityState(
                selectedFilter = InboxFilter.All,
                snapshot = snapshot,
                loaded = true,
                refreshing = true,
                headerRefreshAllowed = true,
            )

        // Cached snapshot rendered on screen -> silent background refresh in header.
        val displayed = activityHasDisplayedSnapshotContent(cachedState, conversationListPending = false)
        assertTrue(displayed)
        assertFalse(
            activityRefreshPresentation(
                headerRefreshing = cachedState.headerRefreshing,
                pullRefreshing = cachedState.pullRefreshing,
                hasDisplayedContent = displayed,
            ).headerRefreshing
        )

        // Cached snapshot renders on frame 0 even while Home's conversationListContext is still pending (#649).
        assertTrue(activityHasDisplayedSnapshotContent(cachedState, conversationListPending = true))
        // To answer loading empty or uncached filter -> not yet displayed.
        assertFalse(
            activityHasDisplayedSnapshotContent(
                cachedState,
                toAnswerUiState = ActivityToAnswerUiState(enabled = true, selected = true),
            )
        )
        val uncachedState = SharedActivityState(selectedFilter = InboxFilter.Mentions, snapshot = null, loading = true)
        val uncachedDisplayed = activityHasDisplayedSnapshotContent(uncachedState, conversationListPending = false)
        assertFalse(uncachedDisplayed)
        assertTrue(
            activityRefreshPresentation(
                headerRefreshing = true,
                pullRefreshing = false,
                hasDisplayedContent = uncachedDisplayed,
            ).headerRefreshing
        )
        // Pull-to-refresh still suppresses the header spinner in favor of the pull indicator.
        assertFalse(
            activityRefreshPresentation(
                headerRefreshing = true,
                pullRefreshing = true,
                hasDisplayedContent = false,
            ).headerRefreshing
        )
        assertTrue(
            activityRefreshPresentation(
                headerRefreshing = true,
                pullRefreshing = true,
                hasDisplayedContent = false,
            ).pullRefreshing
        )
    }
}
