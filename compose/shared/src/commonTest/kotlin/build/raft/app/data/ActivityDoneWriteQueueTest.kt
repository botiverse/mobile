package build.raft.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `#triage:#823` (botiverse/slock #18914 / #18915): the per-server Done write queue. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityDoneWriteQueueTest {

    @Test
    fun fourthWriteOfAServerWaitsUntilOneOfThreeFinishesAndTheyGoInOrder() = runTest {
        val queue = ActivityDoneWriteQueue()
        val gates = (1..5).associateWith { CompletableDeferred<String>() }
        val sent = mutableListOf<Int>()
        val outcomes = mutableMapOf<Int, ActivityDoneWriteOutcome<String>>()
        (1..5).forEach { n ->
            backgroundScope.launch {
                outcomes[n] = queue.send("server-1", mayStillSend = { true }) {
                    sent += n
                    gates.getValue(n).await()
                }
            }
        }
        runCurrent()
        assertEquals(listOf(1, 2, 3), sent)
        assertEquals(3, queue.inFlight("server-1"))
        assertEquals(2, queue.waiting("server-1"))

        gates.getValue(2).complete("done-2")
        runCurrent()
        assertEquals(listOf(1, 2, 3, 4), sent, "the 4th is sent once one of the first three finished")
        assertEquals(ActivityDoneWriteOutcome.Sent("done-2"), outcomes[2])

        gates.getValue(1).complete("done-1")
        runCurrent()
        assertEquals(listOf(1, 2, 3, 4, 5), sent)

        listOf(3, 4, 5).forEach { gates.getValue(it).complete("done-$it") }
        runCurrent()
        assertEquals(0, queue.inFlight("server-1"))
        assertEquals(0, queue.waiting("server-1"))
    }

    @Test
    fun eachServerHasItsOwnThreeSlots() = runTest {
        val queue = ActivityDoneWriteQueue()
        val gate = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        listOf("a", "a", "a", "a", "b").forEachIndexed { index, server ->
            backgroundScope.launch {
                queue.send(server, mayStillSend = { true }) {
                    sent += "$server$index"
                    gate.await()
                }
            }
        }
        runCurrent()
        assertEquals(listOf("a0", "a1", "a2", "b4"), sent)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("a0", "a1", "a2", "b4", "a3"), sent)
    }

    @Test
    fun aQueuedWriteWhoseWriterChangedIsDroppedUnsentAndFreesItsTurn() = runTest {
        val queue = ActivityDoneWriteQueue()
        var signedIn = "user-1"
        val gates = (1..5).associateWith { CompletableDeferred<Unit>() }
        val sent = mutableListOf<Int>()
        val outcomes = mutableMapOf<Int, ActivityDoneWriteOutcome<Unit>>()
        (1..4).forEach { n ->
            backgroundScope.launch {
                outcomes[n] = queue.send("server-1", mayStillSend = { signedIn == "user-1" }) {
                    sent += n
                    gates.getValue(n).await()
                }
            }
        }
        runCurrent()
        assertEquals(listOf(1, 2, 3), sent)

        signedIn = "user-2"
        backgroundScope.launch {
            outcomes[5] = queue.send("server-1", mayStillSend = { signedIn == "user-2" }) {
                sent += 5
                gates.getValue(5).await()
            }
        }
        runCurrent()
        gates.getValue(1).complete(Unit)
        runCurrent()

        assertEquals(ActivityDoneWriteOutcome.NotSentWriterChanged, outcomes[4], "pressed by user-1, its turn came as user-2")
        assertEquals(listOf(1, 2, 3, 5), sent, "the next write takes the dropped one's turn")
    }

    @Test
    fun onSendRunsAtTheSendNotAtThePress() = runTest {
        val queue = ActivityDoneWriteQueue(inFlightCap = 1)
        val gate = CompletableDeferred<Unit>()
        val onSendAt = mutableListOf<String>()
        backgroundScope.launch { queue.send("s", { true }, onSend = { onSendAt += "first" }) { gate.await() } }
        backgroundScope.launch { queue.send("s", { true }, onSend = { onSendAt += "second" }) { } }
        runCurrent()
        assertEquals(listOf("first"), onSendAt)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("first", "second"), onSendAt)
    }

    @Test
    fun aCancelledWaitingWriteLeavesTheLineAndACancelledSentWriteFreesItsSlot() = runTest {
        val queue = ActivityDoneWriteQueue(inFlightCap = 1)
        val sent = mutableListOf<Int>()
        val first = backgroundScope.launch { queue.send("s", { true }) { sent += 1; CompletableDeferred<Unit>().await() } }
        val second = backgroundScope.launch { queue.send("s", { true }) { sent += 2 } }
        runCurrent()
        second.cancel()
        runCurrent()
        assertEquals(0, queue.waiting("s"))

        backgroundScope.launch { queue.send("s", { true }) { sent += 3 } }
        runCurrent()
        assertEquals(listOf(1), sent)
        first.cancel()
        runCurrent()
        assertEquals(listOf(1, 3), sent)
        assertTrue(queue.inFlight("s") == 0 && queue.waiting("s") == 0)
    }
}
