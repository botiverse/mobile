package build.raft.app.thread

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThreadBottomOwnershipAndFocusRetireTest {
    @Test
    fun focusedAnchorRetiresWhenViewportHandsOffToFollowingLatest() {
        assertTrue(shouldRetireFocusedAnchorForFollowingLatest(LazyViewportIntent.FollowingLatest))
        assertFalse(
            shouldRetireFocusedAnchorForFollowingLatest(
                LazyViewportIntent.Anchored(
                    target = LazyViewportAnchorTarget.Message("m1"),
                    offset = 0,
                    layoutGeneration = 1L,
                    placement = LazyViewportAnchorPlacement.Focused,
                    fallback = LazyViewportAnchorFallback.Free,
                )
            )
        )
        assertFalse(shouldRetireFocusedAnchorForFollowingLatest(LazyViewportIntent.UserDragging))
        assertFalse(shouldRetireFocusedAnchorForFollowingLatest(LazyViewportIntent.PinnedTop))
    }

    @Test
    fun bottomSystemGroupToggleKeepsBottomOwnershipOnlyForReversedBottomTail() {
        // Bottom system group at the end of a reversed list while following latest -> zero-flash native growth.
        assertTrue(
            shouldKeepBottomOwnershipForSystemGroupToggle(
                reverseLayout = true,
                canLoadMoreAfter = false,
                canScrollForward = false,
                viewportIntent = LazyViewportIntent.FollowingLatest,
                lastMemberId = "m-last",
                newestMessageId = "m-last",
            )
        )
        // Also when anchored on latest message at the very bottom (!canScrollForward).
        assertTrue(
            shouldKeepBottomOwnershipForSystemGroupToggle(
                reverseLayout = true,
                canLoadMoreAfter = false,
                canScrollForward = false,
                viewportIntent = LazyViewportIntent.Anchored(
                    target = LazyViewportAnchorTarget.Message("m-last"),
                    offset = 0,
                    layoutGeneration = 1L,
                    placement = LazyViewportAnchorPlacement.Focused,
                    fallback = LazyViewportAnchorFallback.Free,
                ),
                lastMemberId = "m-last",
                newestMessageId = "m-last",
            )
        )
        // Mid-history system group (not the newest message) still uses ReadingAnchorKeeper + ExpandReveal.
        assertFalse(
            shouldKeepBottomOwnershipForSystemGroupToggle(
                reverseLayout = true,
                canLoadMoreAfter = false,
                canScrollForward = false,
                viewportIntent = LazyViewportIntent.FollowingLatest,
                lastMemberId = "m-mid",
                newestMessageId = "m-last",
            )
        )
        // Forward list or unloaded newer tail does not take bottom ownership.
        assertFalse(
            shouldKeepBottomOwnershipForSystemGroupToggle(
                reverseLayout = false,
                canLoadMoreAfter = false,
                canScrollForward = false,
                viewportIntent = LazyViewportIntent.FollowingLatest,
                lastMemberId = "m-last",
                newestMessageId = "m-last",
            )
        )
        assertFalse(
            shouldKeepBottomOwnershipForSystemGroupToggle(
                reverseLayout = true,
                canLoadMoreAfter = true,
                canScrollForward = false,
                viewportIntent = LazyViewportIntent.FollowingLatest,
                lastMemberId = "m-last",
                newestMessageId = "m-last",
            )
        )
    }
}
