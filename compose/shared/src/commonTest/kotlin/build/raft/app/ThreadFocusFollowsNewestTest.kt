package build.raft.app

import build.raft.app.thread.LazyViewportAnchorFallback
import build.raft.app.thread.LazyViewportAnchorPlacement
import build.raft.app.thread.LazyViewportAnchorTarget
import build.raft.app.thread.LazyViewportIntent
import build.raft.app.thread.threadFocusFollowsNewest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** #wg-mobile-sync:#582: when a conversation opened on its newest message starts to follow new ones. */
class ThreadFocusFollowsNewestTest {
    private fun follows(
        focusedMessageId: String? = "m70",
        focusSettled: Boolean = true,
        userScrolledSinceFocus: Boolean = false,
        scrollInProgress: Boolean = false,
        intent: LazyViewportIntent = anchoredOn("m70"),
        restedOnListEnd: Boolean = true,
        endWasNewest: Boolean = true,
        newerPagePending: Boolean = false,
    ) = threadFocusFollowsNewest(
        focusedMessageId = focusedMessageId,
        focusSettled = focusSettled,
        userScrolledSinceFocus = userScrolledSinceFocus,
        scrollInProgress = scrollInProgress,
        intent = intent,
        restedOnListEnd = restedOnListEnd,
        endWasNewest = endWasNewest,
        newerPagePending = newerPagePending,
    )

    private fun anchoredOn(messageId: String): LazyViewportIntent =
        LazyViewportIntent.Anchored(
            target = LazyViewportAnchorTarget.Message(messageId),
            offset = 0,
            layoutGeneration = 1L,
            placement = LazyViewportAnchorPlacement.Focused,
            fallback = LazyViewportAnchorFallback.Free,
        )

    @Test
    fun restingOnTheNewestMessageAfterTheFocusItFollows() {
        assertTrue(follows())
    }

    @Test
    fun nothingElseFollows() {
        assertFalse(follows(focusedMessageId = null), "not opened on a message")
        assertFalse(follows(focusSettled = false), "still placing the linked message")
        assertFalse(follows(userScrolledSinceFocus = true), "the reader moved")
        assertFalse(follows(scrollInProgress = true), "the reader is moving")
        assertFalse(follows(intent = anchoredOn("m30")), "reading another message")
        assertFalse(follows(intent = LazyViewportIntent.UserDragging), "a finger is on the list")
        assertFalse(follows(restedOnListEnd = false), "the linked message is up in the history")
        assertFalse(follows(endWasNewest = false), "the window stopped short of the newest message")
        assertFalse(follows(newerPagePending = true), "newer messages are not loaded")
    }
}
