package build.raft.app

import build.raft.app.data.InboxItem
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * #224 (artin's video, frames 120 / 179 / 236): after a Done, the row Done'd before it drew again for one
 * frame. The panel let go of that row (its toast's hold) in the frame its Done was sent, while the Store
 * applies the Done on its own dispatcher and the list drawn from the Store adopts that an effect later.
 *
 * The invariant tested here: the list shown is (rows drawn from the Store) minus (rows the person marked
 * Done and did not undo), computed in one place from one state, and a Done row stays in that state until
 * both the Store's list and the drawn list have let it go. Each step below is one frame's state.
 */
class ActivityDoneListInvariantTest {

    private fun row(key: String) =
        InboxItem(
            key = key,
            kind = InboxItemKind.Channel,
            channelId = ChannelId("ch-$key"),
            channelName = key,
            doneFrontierSeq = "41",
            doneFrontierSeqPresent = true,
        )

    private val a = row("a")
    private val b = row("b")
    private val c = row("c")
    private val d = row("d")

    /** One frame: what the list shows from the rows drawn ([drawn]), the Store's list ([store]) and [done]. */
    private fun shown(drawn: List<InboxItem>, store: List<InboxItem>, done: ActivitySwipeDoneUndoState): List<String> =
        activitySwipeListedItems(drawn, done, store.mapTo(HashSet(), InboxItem::key), emptySet()).map(InboxItem::key)

    /** What SharedInboxPanel.applySwipeDone does: the committed Done moves to the sent hold in the same write. */
    private fun ActivitySwipeDoneTransition.applied(): ActivitySwipeDoneUndoState {
        val committed = commit ?: return state
        return if (activityDoneRemovesStoreRow(committed.item)) state.doneSent(committed.item.key) else state
    }

    private fun ActivitySwipeDoneUndoState.observed(store: List<InboxItem>, drawn: List<InboxItem>) =
        observe(store.mapTo(HashSet(), InboxItem::key), drawn.mapTo(HashSet(), InboxItem::key))

    @Test
    fun theNextDoneNeverDrawsTheRowDoneBeforeIt() {
        val all = listOf(a, b, c, d)
        // Done a: its toast holds it.
        var done = ActivitySwipeDoneUndoState().swipe(a).applied()
        assertEquals(listOf("b", "c", "d"), shown(all, all, done))

        // Done b commits a. The frame of artin's flash: a's Done is sent, the Store has not applied it.
        done = done.swipe(b).applied()
        assertEquals(listOf("c", "d"), shown(drawn = all, store = all, done = done))
        done = done.observed(store = all, drawn = all)
        assertEquals(listOf("c", "d"), shown(drawn = all, store = all, done = done))

        // The Store drops a (and the unread count changes); the drawn list still has it for one frame.
        val storeWithoutA = listOf(b, c, d)
        assertEquals(listOf("c", "d"), shown(drawn = all, store = storeWithoutA, done = done))
        done = done.observed(store = storeWithoutA, drawn = all)
        assertEquals(mapOf("a" to true), done.sentDoneKeys)
        assertEquals(listOf("c", "d"), shown(drawn = all, store = storeWithoutA, done = done))

        // The drawn list adopts the Store's: a is let go, nothing changes on screen.
        assertEquals(listOf("c", "d"), shown(drawn = storeWithoutA, store = storeWithoutA, done = done))
        done = done.observed(store = storeWithoutA, drawn = storeWithoutA)
        assertTrue(done.sentDoneKeys.isEmpty())
        assertEquals(listOf("c", "d"), shown(drawn = storeWithoutA, store = storeWithoutA, done = done))
    }

    @Test
    fun aStaleDrawnListThatKeepsTheRowNeverShowsIt() {
        // Stable order with new rows waiting: the drawn list keeps a row the Store dropped until adoption.
        val all = listOf(a, b, c)
        var done = ActivitySwipeDoneUndoState().swipe(a).applied().flush().applied()
        val storeWithoutA = listOf(b, c)
        repeat(3) {
            done = done.observed(store = storeWithoutA, drawn = all)
            assertEquals(listOf("b", "c"), shown(drawn = all, store = storeWithoutA, done = done))
        }
    }

    @Test
    fun undoBringsTheWaitingRowBackAndTheEarlierDoneStaysOut() {
        val all = listOf(a, b, c)
        var done = ActivitySwipeDoneUndoState().swipe(a).applied()
        done = done.swipe(b).applied()
        done = done.undo(done.pending!!.token)
        assertEquals(listOf("b", "c"), shown(drawn = all, store = all, done = done))
    }

    @Test
    fun aRowTheStoreHoldsAgainAfterDroppingItShows() {
        // The write failed (or newer activity, or an object row's undo): the Store lists it again.
        val all = listOf(a, b)
        var done = ActivitySwipeDoneUndoState().swipe(a).applied().flush().applied()
        done = done.observed(store = listOf(b), drawn = all)
        assertEquals(listOf("b"), shown(drawn = all, store = listOf(b), done = done))
        assertEquals(listOf("a", "b"), shown(drawn = all, store = all, done = done))
        done = done.observed(store = all, drawn = all)
        assertTrue(done.sentDoneKeys.isEmpty())
        assertEquals(listOf("a", "b"), shown(drawn = all, store = all, done = done))
    }

    @Test
    fun aDoneTheStoreRefusesIsNotHeld() {
        // A present but unusable frontier: the Store writes nothing and keeps the row, so the list does too.
        val invalid = row("x").copy(doneFrontierSeq = null)
        assertFalse(activityDoneRemovesStoreRow(invalid))
        val done = ActivitySwipeDoneUndoState().swipe(invalid).applied().flush().applied()
        assertEquals(listOf("x"), shown(drawn = listOf(invalid), store = listOf(invalid), done = done))
        assertTrue(activityDoneRemovesStoreRow(a))
    }

    @Test
    fun anObjectRowDoneUndoneShowsAgainAtOnce() {
        val all = listOf(a, b)
        val done = ActivitySwipeDoneUndoState().doneSent("a")
        assertEquals(listOf("b"), shown(drawn = all, store = all, done = done))
        assertEquals(listOf("a", "b"), shown(drawn = all, store = all, done = done.doneUndone("a")))
    }

    @Test
    fun observingWithNothingSentIsFree() {
        val idle = ActivitySwipeDoneUndoState()
        assertSame(idle, idle.observe(setOf("a"), setOf("a")))
        val sent = idle.doneSent("a")
        assertSame(sent, sent.observe(setOf("a"), setOf("a")))
    }
}
