package build.raft.app.data

import build.raft.app.model.AgentStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Web `liveAgentActivity.ts` behaviour (raft-design people-and-agents/working-agents.md). */
class RaftLiveAgentActivityTest {
    private fun agent(
        id: String,
        status: AgentStatus = AgentStatus.Working,
        name: String = id.uppercase(),
    ) = RaftWorkingAgent(agentId = id, name = name, avatarWireValue = "pixel:random:$id", status = status)

    private fun List<RaftLiveAgentActivityItem>.ids() = map { it.agentId }

    @Test
    fun agentsAreListedInTheOrderTheyStarted() {
        var items = reduceLiveAgentActivity(emptyList(), listOf(agent("niko")), now = 1_000)
        // The presence registry's order says nothing; a later starter goes to the end.
        items = reduceLiveAgentActivity(items, listOf(agent("kirby"), agent("niko")), now = 2_000)
        items = reduceLiveAgentActivity(items, listOf(agent("tenny"), agent("kirby"), agent("niko", AgentStatus.Thinking)), now = 3_000)
        assertEquals(listOf("niko", "kirby", "tenny"), items.ids())
        assertEquals(1_000, items.first().startedAt)
        // A new state updates the row where it is.
        assertEquals(AgentStatus.Thinking, items.first().status)
    }

    @Test
    fun onlyThinkingAndWorkingCount() {
        val items =
            reduceLiveAgentActivity(
                emptyList(),
                listOf(agent("a", AgentStatus.Online), agent("b", AgentStatus.Error), agent("c", AgentStatus.Thinking)),
                now = 0,
            )
        assertEquals(listOf("c"), items.ids())
    }

    @Test
    fun anIdleAgentStaysForTheGraceAndKeepsItsPlaceWhenItResumes() {
        var items = reduceLiveAgentActivity(emptyList(), listOf(agent("niko"), agent("kirby")), now = 0)
        items = reduceLiveAgentActivity(items, listOf(agent("kirby")), now = 1_000)
        assertEquals(listOf("niko", "kirby"), items.ids())
        assertEquals(1_000L, items.first().idleSince)
        assertEquals(1_000L + RaftLiveAgentIdleGraceMillis, nextLiveAgentActivityExpiry(items))

        // Back to work within the grace: same place, same start.
        items = reduceLiveAgentActivity(items, listOf(agent("niko"), agent("kirby")), now = 3_000)
        assertEquals(listOf("niko", "kirby"), items.ids())
        assertNull(items.first().idleSince)
        assertEquals(0L, items.first().startedAt)
        assertNull(nextLiveAgentActivityExpiry(items))
    }

    @Test
    fun anIdleAgentLeavesWhenTheGraceRunsOut() {
        var items = reduceLiveAgentActivity(emptyList(), listOf(agent("niko"), agent("kirby")), now = 0)
        items = reduceLiveAgentActivity(items, listOf(agent("kirby")), now = 1_000)
        assertEquals(listOf("niko", "kirby"), pruneLiveAgentActivity(items, now = 5_999).ids())
        assertEquals(listOf("kirby"), pruneLiveAgentActivity(items, now = 6_000).ids())
        // A later change after the grace drops it too, and a return is a new start at the end.
        items = reduceLiveAgentActivity(items, listOf(agent("kirby")), now = 7_000)
        assertEquals(listOf("kirby"), items.ids())
        items = reduceLiveAgentActivity(items, listOf(agent("niko"), agent("kirby")), now = 8_000)
        assertEquals(listOf("kirby", "niko"), items.ids())
    }

    @Test
    fun nameAndFaceFollowTheDirectory() {
        var items = reduceLiveAgentActivity(emptyList(), listOf(agent("niko", name = "Niko")), now = 0)
        items = reduceLiveAgentActivity(items, listOf(agent("niko", name = "Niko the Second")), now = 10)
        assertEquals("Niko the Second", items.single().name)
    }

    /**
     * Web `botiverse/slock#19329`: a working/thinking row stays until its presence fact settles
     * (idle/online/offline, or dropped from `/agents`) — never dropped after 90 s during a long
     * tool call when unchanged 60 s daemon heartbeats are not rebroadcast.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aWorkingRowStaysUntilItsStateSettlesAndLeavesAfterIdleGrace() = runTest {
        val working = MutableStateFlow(listOf(agent("niko"), agent("kirby", AgentStatus.Thinking)))
        val seen = mutableListOf<List<String>>()
        val job = launch { liveAgentActivityFlow(working, now = { currentTime }).collect { seen += it.ids() } }
        runCurrent()
        assertEquals(listOf("niko", "kirby"), seen.last())

        // Long tool call with no fresh event: stays well past the old 90 s timer.
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertEquals(listOf("niko", "kirby"), seen.last())

        // Settling niko (idle/online/offline or removed on /agents reload) starts the 5 s idle grace.
        working.value = listOf(agent("kirby", AgentStatus.Thinking))
        runCurrent()
        assertEquals(listOf("niko", "kirby"), seen.last(), "still visible during idle grace")

        advanceTimeBy(RaftLiveAgentIdleGraceMillis + 100L)
        runCurrent()
        assertEquals(listOf("kirby"), seen.last(), "left after idle grace")

        // Resuming after leaving is a new start at the end.
        working.value = listOf(agent("niko"), agent("kirby", AgentStatus.Thinking))
        runCurrent()
        assertEquals(listOf("kirby", "niko"), seen.last())
        job.cancel()
    }

    /** Web `clearAgent` (botiverse/slock#19729), with presence as the app reads it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aFailedAgentLeavesAtOnceAndReturnsOnlyWhenItWorksAgain() = runTest {
        val working = MutableStateFlow(listOf(agent("niko"), agent("kirby")))
        val store = SharedLiveAgentActivityStore(backgroundScope, workingAgents = { working }, now = { currentTime })
        val items = store.itemsFlow("server-1")
        backgroundScope.launch { items.collect {} }
        runCurrent()
        assertEquals(listOf("niko", "kirby"), items.value.ids())

        // The failure comes before niko's own "online": only niko leaves.
        store.clearFailedAgent("server-2", "kirby")
        store.clearFailedAgent("server-1", "niko")
        runCurrent()
        assertEquals(listOf("kirby"), items.value.ids())

        // Another agent's update still carries niko's old "working".
        advanceTimeBy(100)
        working.value = listOf(agent("niko"), agent("kirby"), agent("tenny"))
        runCurrent()
        assertEquals(listOf("kirby", "tenny"), items.value.ids())

        // Niko's "online" lands: no idle grace for it.
        working.value = listOf(agent("kirby"), agent("tenny"))
        runCurrent()
        assertEquals(listOf("kirby", "tenny"), items.value.ids())

        // Working again shows it at once.
        working.value = listOf(agent("niko"), agent("kirby"), agent("tenny"))
        runCurrent()
        assertEquals(listOf("kirby", "tenny", "niko"), items.value.ids())
    }

    /** The server can skip an "online" that a new turn replaced at once: presence then never leaves "working". */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aFailedAgentThatKeepsWorkingIsListedAgainAfterTheGrace() = runTest {
        val store =
            SharedLiveAgentActivityStore(
                backgroundScope,
                workingAgents = { MutableStateFlow(listOf(agent("niko"))) },
                now = { currentTime },
            )
        val items = store.itemsFlow("server-1")
        backgroundScope.launch { items.collect {} }
        runCurrent()
        store.clearFailedAgent("server-1", "niko")
        advanceTimeBy(RaftLiveAgentIdleGraceMillis - 1)
        runCurrent()
        assertEquals(emptyList(), items.value.ids())
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("niko"), items.value.ids())
    }

    /** Idle within its grace when the failure arrives: leaves at once; its Workers keep it in the workspace list. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aFailedAgentInItsIdleGraceLeavesButStaysListedForItsWorkers() = runTest {
        val working = MutableStateFlow(listOf(agent("niko")))
        val workerBusy = MutableStateFlow(emptyList<RaftWorkingAgent>())
        val store =
            SharedLiveAgentActivityStore(
                backgroundScope,
                workingAgents = { working },
                workerBusyAgents = { workerBusy },
                now = { currentTime },
            )
        val own = store.itemsFlow("server-1")
        val workspace = store.workspaceItemsFlow("server-1")
        backgroundScope.launch { workspace.collect {} }
        runCurrent()
        working.value = emptyList()
        workerBusy.value = listOf(agent("niko", AgentStatus.Online).copy(runningWorkers = 2))
        runCurrent()
        assertEquals(listOf("niko"), own.value.ids())

        store.clearFailedAgent("server-1", "niko")
        runCurrent()
        assertEquals(emptyList(), own.value.ids())
        assertEquals(listOf("niko" to 2), workspace.value.map { it.agentId to it.runningWorkers })
    }
}
