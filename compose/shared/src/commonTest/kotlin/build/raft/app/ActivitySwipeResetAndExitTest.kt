package build.raft.app

import build.raft.app.data.InboxItem
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.thread.key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi

/**
 * #proj-mobile:#68 items 3 & 4: serialized Activity swipe reset state machine (no same-frame stuck
 * offset or snapTo vs animateTo MutatorMutex race, try/finally cleanup, tab-switch dismissal) and
 * coordinated Done full-width expansion + height-collapse exit without snap-back flash.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivitySwipeResetAndExitTest {

    private fun sampleItem(key: String, at: String = "2026-11-05T10:00:00Z", kind: InboxItemKind = InboxItemKind.Channel) =
        InboxItem(
            key = key,
            kind = kind,
            channelId = ChannelId("ch-$key"),
            channelName = key,
            latestActivityAt = at,
            lastMessageAt = at,
        )

    @Test
    fun inFlightSwipeDoneAndUnfollowFlushOnScrollOffDisposalAndListDropWithoutDoubleCommit() {
        val swipedDone = sampleItem("row-done", at = "2026-11-05T11:50:00Z")
        val swipedUnfollow = sampleItem("thread-unfollow", at = "2026-11-05T11:40:00Z", kind = InboxItemKind.Thread)
        val collapseDone = sampleItem("row-menu", at = "2026-11-05T11:30:00Z")

        val state =
            ActivityRowExitState()
                .start(
                    item = swipedDone,
                    actionId = "done",
                    mode = ActivityRowExitMode.Swipe,
                    ownerIdentity = "owner-a",
                    listOwnerUserId = "user-1",
                    listOwnerServerId = "server-1",
                )
                .start(
                    item = swipedUnfollow,
                    actionId = "unfollow-thread",
                    mode = ActivityRowExitMode.Swipe,
                    ownerIdentity = "owner-a",
                    listOwnerUserId = "user-1",
                    listOwnerServerId = "server-1",
                )
                .start(
                    item = collapseDone,
                    actionId = "done",
                    mode = ActivityRowExitMode.Collapse,
                    ownerIdentity = "owner-a",
                    listOwnerUserId = "user-1",
                    listOwnerServerId = "server-1",
                )

        // Swipe exits are tracked in the unified map without triggering the non-swipe exiting collapse flag.
        assertTrue(state.isExiting(swipedDone.key))
        assertFalse(state.isCollapseExiting(swipedDone.key, "owner-a"))
        assertTrue(state.isExiting(swipedUnfollow.key))
        assertFalse(state.isCollapseExiting(swipedUnfollow.key, "owner-a"))
        assertTrue(state.isCollapseExiting(collapseDone.key, "owner-a"))
        assertFalse(state.isCollapseExiting(collapseDone.key, "owner-b"))

        // 1. Row scrolled off and disposed mid-swipe-Done: complete(key) commits once; later flush skips it.
        val committed = mutableListOf<ActivityPendingRowExit>()
        val (afterRowDispose, rowDisposedExit) = state.complete(swipedDone.key)
        rowDisposedExit?.let(committed::add)
        assertEquals(1, committed.size)
        assertEquals(swipedDone, committed[0].item)
        assertEquals("done", committed[0].actionId)
        assertNull(afterRowDispose.complete(swipedDone.key).second, "second complete must be a no-op")

        // 2. lazyItemKeys drops swipedUnfollow mid-collapse: retainOrCommitDropped commits it with captured owner.
        val (afterDrop, dropped) = afterRowDispose.retainOrCommitDropped(listOf(collapseDone.key))
        committed += dropped
        assertEquals(2, committed.size)
        assertEquals(swipedUnfollow, committed[1].item)
        assertEquals("unfollow-thread", committed[1].actionId)
        assertEquals("user-1", committed[1].listOwnerUserId)
        assertEquals("server-1", committed[1].listOwnerServerId)
        assertNull(afterDrop.complete(swipedUnfollow.key).second, "dropped exit must not double-commit on dispose")

        // 3. Owner disposal flushes remaining exit; any late row disposal afterward is a no-op.
        val (afterOwnerFlush, ownerFlushed) = afterDrop.flushAll()
        committed += ownerFlushed
        assertEquals(3, committed.size)
        assertEquals(collapseDone, committed[2].item)
        assertNull(afterOwnerFlush.complete(collapseDone.key).second, "late row dispose after owner flush must not double-commit")
        assertTrue(afterOwnerFlush.flushAll().second.isEmpty())
    }

    @Test
    fun activitySwipeListHostStateUpdateCloseAndBeforeFilterChangeFlushWorkTogether() {
        val host = ActivitySwipeListHostState()
        host.updateOpenRow(host.openRow.change("row-a", ActivitySwipeSide.End))
        assertEquals("row-a", host.openRow.key)
        assertEquals(ActivitySwipeSide.End, host.openRow.openSide("row-a"))

        var flushed = 0
        host.beforeFilterChangeFlush = {
            flushed += 1
            host.close()
        }
        host.flushBeforeFilterChange()
        assertEquals(1, flushed)
        assertNull(host.openRow.key)
        assertNull(host.openRow.openSide("row-a"))

        host.updateOpenRow(host.openRow.change("row-b", ActivitySwipeSide.Start))
        assertEquals(ActivitySwipeSide.Start, host.openRow.openSide("row-b"))
        host.updateOpenRow(host.openRow.retain(emptyList()))
        assertNull(host.openRow.key)
    }
}
