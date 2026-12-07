package build.raft.app.data

import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SharedJointActorDirectoryTest {
    private val server = ServerId("6f1c2a0e-1111-4c4c-8a8a-000000000001")
    private val peerServer = "6f1c2a0e-2222-4c4c-8a8a-000000000002"

    private fun uuid(n: Int): String = "0b6f7d1e-0000-4e4e-9b9b-${n.toString().padStart(12, '0')}"

    private fun human(n: Int) = ActorResolveRef(MemberKind.Human, uuid(n))

    private fun agent(n: Int) = ActorResolveRef(MemberKind.Agent, uuid(n))

    private fun resolvedActorOf(ref: ActorResolveRef, avatar: String? = null) =
        ResolvedActor(
            kind = ref.kind,
            id = ref.id,
            homeServerId = peerServer,
            name = "peer-${ref.id.takeLast(2)}",
            displayName = null,
            avatarUrl = avatar,
            gravatarHash = null,
        )

    private class Harness(
        scope: CoroutineScope,
        val known: MutableSet<String> = mutableSetOf(),
        var answer: suspend (List<ActorResolveRef>) -> ActorResolveOutcome,
    ) {
        val accountFlow = MutableStateFlow<String?>("user-1")
        var account: String?
            get() = accountFlow.value
            set(value) {
                accountFlow.value = value
            }
        val calls = mutableListOf<List<ActorResolveRef>>()

        private fun ownerOf(serverId: ServerId, account: String?) =
            account?.let { ProcessServerMembersOwner("https://api.test", it, serverId.value) }

        val directory =
            SharedJointActorDirectory(
                coroutineScope = scope,
                owner = { serverId -> ownerOf(serverId, account) },
                ownerFlow = { serverId -> accountFlow.map { ownerOf(serverId, it) } },
                knownLocally = { _, ref -> ref.id in known },
                resolve = { _, refs ->
                    calls += refs
                    answer(refs)
                },
            )
    }

    private fun TestScope.harness(
        answer: suspend (List<ActorResolveRef>) -> ActorResolveOutcome = { ActorResolveOutcome.Resolved(emptyList()) },
    ) =
        // Batches run on the test scheduler as foreground work, so advanceUntilIdle drives their
        // debounce and requests (backgroundScope work would be left pending).
        Harness(scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), answer = answer)

    @Test
    fun actorUpdatedReplacesTheRowForTheCurrentOwnerOnly() = runTest {
        val h = harness { refs -> ActorResolveOutcome.Resolved(refs.map { resolvedActorOf(it, "https://cdn.test/old.webp") }) }
        h.directory.request(server, listOf(agent(2)))
        advanceUntilIdle()
        assertEquals("https://cdn.test/old.webp", h.directory.current(server, uuid(2))?.avatarUrl)

        // slock actor:updated: the other server's agent renamed itself and changed its avatar.
        h.directory.applyActorUpdated(
            server,
            resolvedActorOf(agent(2), "https://cdn.test/new.webp").copy(name = "nova", displayName = "Nova"),
        )
        val row = h.directory.current(server, uuid(2), MemberKind.Agent)
        assertEquals("https://cdn.test/new.webp", row?.avatarUrl)
        assertEquals("Nova", row?.displayName)
        // No re-resolve.
        assertEquals(1, h.calls.size)

        // Signed out: nothing is written.
        h.account = null
        h.directory.applyActorUpdated(server, resolvedActorOf(agent(3)))
        h.account = "user-1"
        assertNull(h.directory.current(server, uuid(3)))
    }

    @Test
    fun anOlderServerOrAGuestTurnsTheScopeOffForTheSession() = runTest {
        val h = harness { ActorResolveOutcome.Unavailable }
        h.directory.request(server, listOf(human(1)))
        advanceUntilIdle()
        h.directory.request(server, listOf(human(2)))
        advanceUntilIdle()
        assertEquals(listOf(listOf(human(1))), h.calls)
        assertNull(h.directory.current(server, uuid(1)))

        // A new session (clear on sign-out) may ask again.
        h.directory.clear()
        h.directory.request(server, listOf(human(2)))
        advanceUntilIdle()
        assertEquals(listOf(listOf(human(1)), listOf(human(2))), h.calls)
    }

    @Test
    fun moreThanTwoHundredRefsGoInChunks() = runTest {
        val h = harness()
        h.directory.request(server, (1..450).map(::human))
        advanceUntilIdle()
        assertEquals(listOf(200, 200, 50), h.calls.map { it.size })
        assertEquals(450, h.calls.flatten().toSet().size)
    }

    @Test
    fun anAnswerForAScopeNoLongerCurrentIsDropped() = runTest {
        val gate = CompletableDeferred<Unit>()
        val h = harness { refs ->
            gate.await()
            ActorResolveOutcome.Resolved(refs.map { resolvedActorOf(it, "https://cdn.test/a.webp") })
        }
        h.directory.request(server, listOf(human(1)))
        advanceUntilIdle()
        h.account = "user-2"
        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(h.directory.current(server, uuid(1)))
        h.account = "user-1"
        assertNull(h.directory.current(server, uuid(1)), "user-1's late answer was not written either")
    }

    @Test
    fun clearDuringAFlightDropsItsAnswerAndForgetsAskedRefs() = runTest {
        val gate = CompletableDeferred<Unit>()
        var answered = 0
        val h = harness { refs ->
            if (answered++ == 0) gate.await()
            ActorResolveOutcome.Resolved(refs.map { resolvedActorOf(it) })
        }
        h.directory.request(server, listOf(human(1)))
        advanceUntilIdle()
        h.directory.clear()
        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(h.directory.current(server, uuid(1)))

        h.directory.request(server, listOf(human(1)))
        advanceUntilIdle()
        assertEquals(2, h.calls.size)
        assertEquals(uuid(1), h.directory.current(server, uuid(1))?.id)

        h.directory.clearServer(server)
        assertNull(h.directory.current(server, uuid(1)))
    }

    @Test
    fun aRefQueuedWhileABatchIsAnsweredGoesInTheNextBatch() = runTest {
        lateinit var h: Harness
        h = harness { refs ->
            // The batch is finishing: a row mounts and asks for another sender.
            if (refs.first() == human(1)) h.directory.request(server, listOf(human(2)))
            ActorResolveOutcome.Resolved(refs.map { resolvedActorOf(it) })
        }
        h.directory.request(server, listOf(human(1)))
        advanceUntilIdle()
        assertEquals(listOf(listOf(human(1)), listOf(human(2))), h.calls)
        assertEquals(uuid(2), h.directory.current(server, uuid(2))?.id)
    }

    @Test
    fun aRequestAfterABatchEndedWithNothingToSendStartsANewOne() = runTest {
        val h = harness()
        h.directory.request(server, listOf(human(1)))
        // The roster learns the only queued ref: the flight ends without a request.
        h.known += uuid(1)
        advanceUntilIdle()
        assertTrue(h.calls.isEmpty())

        h.directory.request(server, listOf(human(2)))
        advanceUntilIdle()
        assertEquals(listOf(listOf(human(2))), h.calls)
    }

    @Test
    fun aRowMountedBeforeTheOwnerIsKnownAsksOnceItAppears() = runTest {
        val h = harness { refs -> ActorResolveOutcome.Resolved(refs.map { resolvedActorOf(it, "https://cdn.test/a.webp") }) }
        h.account = null
        val emissions = mutableListOf<ResolvedActor?>()
        // A foreground collector, so advanceUntilIdle also drives its reaction to the owner.
        val row = launch { h.directory.actorFlow(server, human(1)).toList(emissions) }
        advanceUntilIdle()
        assertTrue(h.calls.isEmpty(), "no owner, no scope: nothing asked")

        h.account = "user-1"
        advanceUntilIdle()
        assertEquals(listOf(listOf(human(1))), h.calls)
        assertEquals("https://cdn.test/a.webp", emissions.last()?.avatarUrl)

        // Account switch: the new owner's scope asks for itself; the old row is not shown.
        h.account = "user-2"
        advanceUntilIdle()
        assertEquals(listOf(listOf(human(1)), listOf(human(1))), h.calls)
        assertEquals(uuid(1), emissions.last()?.id)
        row.cancel()
    }

    @Test
    fun actorInvalidatedDropsCurrentScopeRowAndReResolvesDeletedAt() = runTest {
        val deletedAt = "2026-12-07T02:30:00.000Z"
        var phase = 0
        val h =
            harness { refs ->
                ActorResolveOutcome.Resolved(
                    refs.map { ref ->
                        resolvedActorOf(ref, "https://cdn.test/a.webp").copy(
                            deletedAt = if (phase == 0) null else deletedAt,
                        )
                    }
                )
            }
        h.directory.request(server, listOf(agent(2)))
        advanceUntilIdle()
        assertNull(h.directory.current(server, uuid(2), MemberKind.Agent)?.deletedAt)
        assertEquals(1, h.calls.size)

        // Agent gets deleted on peer server -> actor:invalidated drops cached row and re-resolves it.
        phase = 1
        h.directory.applyActorInvalidated(
            server,
            listOf(
                agent(2),
                // Untracked peer ref should not trigger an unsolicited resolve batch.
                agent(9),
                // Malformed id ignored.
                ActorResolveRef(MemberKind.Agent, "not-a-uuid"),
            ),
        )
        advanceUntilIdle()
        assertEquals(2, h.calls.size)
        assertEquals(listOf(agent(2)), h.calls.last())
        assertEquals(deletedAt, h.directory.current(server, uuid(2), MemberKind.Agent)?.deletedAt)

        // Signed out: invalidation touches nothing.
        h.account = null
        h.directory.applyActorInvalidated(server, listOf(agent(2)))
        h.account = "user-1"
        assertEquals(deletedAt, h.directory.current(server, uuid(2), MemberKind.Agent)?.deletedAt)
    }

    @Test
    fun socketReconnectMarksExternalActorsForOneBackgroundReResolve() = runTest {
        val deletedAt = "2026-12-07T02:35:00.000Z"
        var phase = 0
        val h =
            harness { refs ->
                ActorResolveOutcome.Resolved(
                    refs.map { ref ->
                        resolvedActorOf(ref, "https://cdn.test/a.webp").copy(
                            deletedAt = if (phase == 0) null else deletedAt,
                        )
                    }
                )
            }
        h.directory.onRoomsJoined(server, transportEpoch = 1L)
        h.directory.request(server, listOf(agent(2)))
        advanceUntilIdle()
        assertEquals(1, h.calls.size)
        assertNull(h.directory.current(server, uuid(2), MemberKind.Agent)?.deletedAt)

        // Repeated request in same connection does not re-ask.
        h.directory.request(server, listOf(agent(2)))
        advanceUntilIdle()
        assertEquals(1, h.calls.size)

        // Reconnect after being offline: kept row stays visible (no flash), next show re-resolves once.
        phase = 1
        h.directory.onRoomsJoined(server, transportEpoch = 2L)
        assertEquals("https://cdn.test/a.webp", h.directory.current(server, uuid(2), MemberKind.Agent)?.avatarUrl)
        h.directory.request(server, listOf(agent(2)))
        advanceUntilIdle()
        assertEquals(2, h.calls.size)
        assertEquals(deletedAt, h.directory.current(server, uuid(2), MemberKind.Agent)?.deletedAt)

        // Still only once per connection.
        h.directory.request(server, listOf(agent(2)))
        advanceUntilIdle()
        assertEquals(2, h.calls.size)
    }
}
