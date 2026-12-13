package build.raft.app

import build.raft.app.data.InboxItem
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * #224 (artin's video, frames 120 / 179 / 236): after a Done, the row Done'd before it drew again for one
 * frame. The panel let go of that row in the frame its Done was sent, while the Store applies the Done on
 * its own dispatcher, and the presented copy adopts the Store's list an effect later.
 *
 * The invariant: the list shown is (the Store's rows now, in the presented order) minus (rows the person
 * marked Done and did not undo), computed in one place. Each step below is one frame's state.
 */
class ActivityDoneListInvariantTest {

    private fun row(key: String, seq: String = "41") =
        InboxItem(
            key = key,
            kind = InboxItemKind.Channel,
            channelId = ChannelId("ch-$key"),
            channelName = key,
            latestActivitySeq = seq,
            doneFrontierSeq = seq,
            doneFrontierSeqPresent = true,
        )

    private val a = row("a")
    private val b = row("b")
    private val c = row("c")
    private val d = row("d")

    /** One frame: what the list shows from the presented order, the Store's list now and [done]. */
    private fun shown(presented: List<InboxItem>, store: List<InboxItem>, done: ActivitySwipeDoneUndoState): List<String> =
        activitySwipeListedItems(activityDrawnItems(presented, store), done, emptySet()).map(InboxItem::key)

    /** What SharedInboxPanel.applySwipeDone does: a committed Done (never Unfollow/Mute) moves to the sent hold in the same write. */
    private fun ActivitySwipeDoneTransition.applied(nowMillis: Long = 0L): ActivitySwipeDoneUndoState {
        val committed = commit ?: return state
        return if (committed.action == ActivitySwipeDeferredAction.Done && activityDoneRemovesStoreRow(committed.item)) {
            state.doneSent(committed.item, nowMillis)
        } else {
            state
        }
    }

    @Test
    fun theNextDoneNeverDrawsTheRowDoneBeforeIt() {
        val all = listOf(a, b, c, d)
        // Done a: its toast holds it.
        var done = ActivitySwipeDoneUndoState().swipe(a).applied()
        assertEquals(listOf("b", "c", "d"), shown(all, all, done))

        // Done b commits a. The frame of artin's flash: a's Done is sent, the Store has not applied it.
        done = done.swipe(b).applied()
        assertEquals(listOf("c", "d"), shown(presented = all, store = all, done = done))
        done = done.observe(all, nowMillis = 16L)
        assertEquals(listOf("c", "d"), shown(presented = all, store = all, done = done))

        // The Store drops a (the unread count changes); the presented copy still has it for a frame.
        val storeWithoutA = listOf(b, c, d)
        assertEquals(listOf("c", "d"), shown(presented = all, store = storeWithoutA, done = done))
        done = done.observe(storeWithoutA, nowMillis = 32L)
        assertTrue(done.sentDone.isEmpty(), "the Store dropped it: from now on it is the Store's to list")
        assertEquals(listOf("c", "d"), shown(presented = all, store = storeWithoutA, done = done))
        assertEquals(listOf("c", "d"), shown(presented = storeWithoutA, store = storeWithoutA, done = done))
    }

    @Test
    fun aRowTheStoreDroppedNeverStaysWhileNewRowsWaitBehindThePill() {
        // Stable order: a new row n waits behind the "new updates" pill; the presented order keeps a
        // (Done, dropped by the Store) and does not adopt the Store's order yet.
        val n = row("n")
        val presented = listOf(a, b, c)
        val store = listOf(n, b, c)
        val done = ActivitySwipeDoneUndoState()
        repeat(3) { assertEquals(listOf("b", "c"), shown(presented = presented, store = store, done = done)) }
        assertEquals(listOf("b", "c"), activityDrawnItems(presented, store).map(InboxItem::key), "n waits for adoption")
    }

    @Test
    fun theDrawnListKeepsThePresentedRowsTheStoreStillLists() {
        // Content and order stay presented (the top edge settles with them); only dropped rows go at once.
        val newerB = row("b", seq = "42")
        assertEquals(listOf(a, b), activityDrawnItems(listOf(a, b, c), listOf(newerB, a)))
        // An empty Store list is a loaded, empty one: nothing presented is drawn.
        assertEquals(emptyList(), activityDrawnItems(listOf(a, b), emptyList()))
    }

    @Test
    fun doneOnTheLastRowNeverDrawsItAgain() {
        val only = listOf(a)
        var done = ActivitySwipeDoneUndoState().swipe(a).applied()
        assertEquals(emptyList(), shown(presented = only, store = only, done = done))
        // The toast ends: a's Done is sent, the Store has not applied it.
        done = done.flush().applied()
        assertEquals(emptyList(), shown(presented = only, store = only, done = done))
        // The Store drops it: its list is empty, and the hold is forgotten before the copy catches up.
        done = done.observe(emptyList(), nowMillis = 16L)
        assertTrue(done.sentDone.isEmpty())
        assertEquals(emptyList(), shown(presented = only, store = emptyList(), done = done))
        assertEquals(emptyList(), shown(presented = emptyList(), store = emptyList(), done = done))
    }

    @Test
    fun undoBringsTheWaitingRowBackAndTheEarlierDoneStaysOut() {
        val all = listOf(a, b, c)
        var done = ActivitySwipeDoneUndoState().swipe(a).applied()
        done = done.swipe(b).applied()
        done = done.undo(done.pending!!.token)
        assertEquals(listOf("b", "c"), shown(presented = all, store = all, done = done))
    }

    @Test
    fun aRowTheStoreListsWithNewerActivityShowsAgain() {
        val all = listOf(a, b)
        val done = ActivitySwipeDoneUndoState().swipe(a).applied().flush().applied()
        assertEquals(listOf("b"), shown(presented = all, store = all, done = done))
        // Dropped and listed again with newer activity, even if no frame saw it gone.
        val newerA = row("a", seq = "42")
        val storeAgain = listOf(newerA, b)
        assertEquals(listOf("a", "b"), shown(presented = storeAgain, store = storeAgain, done = done))
        assertTrue(done.observe(storeAgain, nowMillis = 16L).sentDone.isEmpty())
    }

    @Test
    fun aRowTheStoreNeverDropsShowsAgainAfterTheHold() {
        // The Store refused the write (its own copy had no usable frontier, another owner, ...): it keeps
        // listing the row, unchanged. The hold lets go after ActivitySentDoneHoldMillis.
        val all = listOf(a, b)
        var done = ActivitySwipeDoneUndoState().swipe(a).applied(nowMillis = 1_000L).flush().applied(nowMillis = 1_000L)
        assertEquals(1_000L + ActivitySentDoneHoldMillis, done.nextSentDoneExpiryMillis())
        done = done.observe(all, nowMillis = 1_000L + ActivitySentDoneHoldMillis - 1)
        assertEquals(listOf("b"), shown(presented = all, store = all, done = done))
        done = done.observe(all, nowMillis = 1_000L + ActivitySentDoneHoldMillis)
        assertTrue(done.sentDone.isEmpty())
        assertNull(done.nextSentDoneExpiryMillis())
        assertEquals(listOf("a", "b"), shown(presented = all, store = all, done = done))
    }

    @Test
    fun aDoneTheStoreRefusesIsNotHeld() {
        // A present but unusable frontier: the Store writes nothing and keeps the row, so the list does too.
        val invalid = row("x").copy(doneFrontierSeq = null)
        assertFalse(activityDoneRemovesStoreRow(invalid))
        val done = ActivitySwipeDoneUndoState().swipe(invalid).applied().flush().applied()
        assertEquals(listOf("x"), shown(presented = listOf(invalid), store = listOf(invalid), done = done))
        assertTrue(activityDoneRemovesStoreRow(a))
    }

    @Test
    fun anObjectRowDoneUndoneShowsAgainAtOnce() {
        val all = listOf(a, b)
        val done = ActivitySwipeDoneUndoState().doneSent(a, nowMillis = 0L)
        assertEquals(listOf("b"), shown(presented = all, store = all, done = done))
        assertEquals(listOf("a", "b"), shown(presented = all, store = all, done = done.doneUndone("a")))
    }

    @Test
    fun observingWithNothingToForgetIsFree() {
        val idle = ActivitySwipeDoneUndoState()
        assertSame(idle, idle.observe(listOf(a), nowMillis = 0L))
        val sent = idle.doneSent(a, nowMillis = 0L)
        assertSame(sent, sent.observe(listOf(a), nowMillis = 1L))
    }

    private fun threadRow(key: String, following: Boolean = true) =
        row(key).copy(
            kind = InboxItemKind.Thread,
            threadChannelId = ChannelId("thread-$key"),
            isFollowing = following,
        )

    private fun shownWithUnfollows(
        presented: List<InboxItem>,
        store: List<InboxItem>,
        done: ActivitySwipeDoneUndoState,
        unfollows: ActivityCommittedUnfollowState,
    ): List<String> =
        activitySwipeListedItems(
            drawn = activityDrawnItems(presented, store),
            done = done,
            unfollows = unfollows,
            storeItems = store,
        ).map(InboxItem::key)

    @Test
    fun committedUnfollowNeverFlashesInAllOrFilteredTabsAndRestoresOnFailureOrRefollow() {
        val ta = threadRow("ta", following = true)
        val tb = threadRow("tb", following = true)
        val tc = threadRow("tc", following = true)
        val initialAll = listOf(ta, tb, tc)

        // Frame 0: ta swiped Unfollow -> hidden by pending Undo toast.
        var unfollows = ActivityCommittedUnfollowState()
        val firstSwipe = ActivitySwipeDoneUndoState().swipe(ta, ActivitySwipeDeferredAction.Unfollow)
        var done = firstSwipe.state
        assertEquals(listOf("tb", "tc"), shownWithUnfollows(initialAll, initialAll, done, unfollows))

        // Frame 1: tb swiped Done -> commits ta's Unfollow in the same write, before Store projects ta.
        val secondSwipe = done.swipe(tb, ActivitySwipeDeferredAction.Done)
        done = secondSwipe.applied()
        unfollows = unfollows.dispatch(secondSwipe.commit!!.item.key)
        assertEquals(listOf("tc"), shownWithUnfollows(presented = initialAll, store = initialAll, done = done, unfollows = unfollows))
        // Observing while Store has not projected ta yet keeps ta in dispatchedKeys -> still zero flash.
        unfollows = unfollows.observe(initialAll)
        assertTrue("ta" in unfollows.dispatchedKeys)
        assertEquals(listOf("tc"), shownWithUnfollows(presented = initialAll, store = initialAll, done = done, unfollows = unfollows))

        // Frame 2 (All / Pinned): Store projects ta.isFollowing = false (still keeps ta in storeItems!),
        // while presentedItems still holds the old ta (isFollowing = true) for one more frame.
        val storeAllAfterUnfollow = listOf(ta.copy(isFollowing = false), tb, tc)
        assertEquals(listOf("tc"), shownWithUnfollows(presented = initialAll, store = storeAllAfterUnfollow, done = done, unfollows = unfollows))
        unfollows = unfollows.observe(storeAllAfterUnfollow)
        assertFalse("ta" in unfollows.dispatchedKeys)
        assertTrue("ta" in unfollows.committedKeys)
        // Still zero flash even after dispatchedKeys cleared and before presentedItems updates!
        assertEquals(listOf("tc"), shownWithUnfollows(presented = initialAll, store = storeAllAfterUnfollow, done = done, unfollows = unfollows))

        // Frame 3: presentedItems catches up to storeAllAfterUnfollow -> ta stays out for this visit.
        assertEquals(listOf("tc"), shownWithUnfollows(presented = storeAllAfterUnfollow, store = storeAllAfterUnfollow, done = done, unfollows = unfollows))

        // Re-follow or async failure flips store's ta back to isFollowing = true -> ta shows again at once.
        val storeRefollowed = listOf(ta, tb, tc)
        assertEquals(listOf("ta", "tc"), shownWithUnfollows(presented = storeRefollowed, store = storeRefollowed, done = done, unfollows = unfollows))
        unfollows = unfollows.observe(storeRefollowed)
        assertTrue(unfollows.isEmpty)

        // Same-turn rejection before Store ever projected false: settle(keepCommitted = false) restores at once.
        val rejected = ActivityCommittedUnfollowState().dispatch("ta").settle("ta", keepCommitted = false)
        assertTrue(rejected.isEmpty)
        assertEquals(listOf("ta", "tb", "tc"), shownWithUnfollows(initialAll, initialAll, ActivitySwipeDoneUndoState(), rejected))
    }
}
