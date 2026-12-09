package build.raft.app.data

import build.raft.app.network.RaftDeviceMonotonicClockSnapshot
import build.raft.app.network.RaftProcessVisibilitySnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

/** The pull loop of `GET /api/sync/changes` (botiverse/slock 0d030e341, PR #11459 client loop). */
class SyncChangesEngineTest {
    private val preferences = SyncTestPreferences()
    private val cursors = RaftSyncCursorStore(preferences)

    private fun engine(api: RaftSyncChangesApi, sink: RaftSyncChangesSink, maxPages: Int = SYNC_CHANGES_MAX_PAGES_PER_PULL) =
        RaftSyncChangesEngine(api = api, cursors = cursors, sink = sink, maxPagesPerPull = maxPages)

    @Test
    fun `first sync reads the cursor then takes every snapshot then pulls from that cursor`() = runTest {
        val api =
            ScriptedSyncChangesApi(
                syncPage(syncChangesBody("c1.10.100")),
                syncPage(syncChangesBody("c1.12.100", changes = listOf(syncDelete(11, "agent", "a-1")))),
            )
        val sink = RecordingSyncChangesSink()

        val result = engine(api, sink).pull(syncTestScope, trigger = "test")

        assertEquals(listOf(null, "c1.10.100"), api.sinces)
        assertEquals(listOf("snapshots:first_sync", "apply"), sink.log)
        assertEquals(RaftSyncSnapshot.All, sink.snapshotReloads.single().first)
        assertEquals(setOf("a-1"), sink.plans.single().deletesOf(RaftSyncRowEntity.Agent))
        assertEquals("c1.12.100", cursors.read(syncTestScope))
        assertEquals(RaftSyncPullResult.Synced(pages = 1, changes = 1, firstSync = true, resetReason = null, truncated = false), result)
    }

    @Test
    fun `the reconnect pull jitter is uniform up to two seconds`() {
        val random = kotlin.random.Random(7)
        val delays = List(500) { reconnectRefetchJitterMillis(random, SYNC_CHANGES_RECONNECT_PULL_JITTER_MAX_MILLIS) }
        assertTrue(delays.all { it in 0L..2_000L })
        assertTrue(delays.any { it < 500L } && delays.any { it > 1_500L })
    }

    @Test
    fun `two failures in a row on the same cursor forget it and ask for the fallback`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        var calls = 0
        val api =
            RaftSyncChangesApi { _, _, _ ->
                calls += 1
                if (calls == 1) kotlinx.coroutines.awaitCancellation() else RaftSyncChangesFetch.Failed("http_0")
            }
        val engine = RaftSyncChangesEngine(api = api, cursors = cursors, sink = RecordingSyncChangesSink())

        assertTrue(assertIs<RaftSyncPullResult.Failed>(engine.pull(syncTestScope, trigger = "reconnect")).cursorKept)
        val second = assertIs<RaftSyncPullResult.Failed>(engine.pull(syncTestScope, trigger = "foreground"))

        assertEquals(RaftSyncPullResult.Failed("http_0"), second)
        assertTrue(second.needsFullRefetchFallback)
        assertNull(cursors.read(syncTestScope))
        assertEquals(0, cursors.failures(syncTestScope))
    }

    @Test
    fun `an invalid cursor is forgotten at once and a failure other than network 5xx or timeout too`() = runTest {
        cursors.write(syncTestScope, "c0.bogus")
        val invalid =
            engine(
                ScriptedSyncChangesApi(RaftSyncChangesFetch.InvalidCursor, RaftSyncChangesFetch.InvalidCursor),
                RecordingSyncChangesSink(),
            ).pull(syncTestScope, trigger = "foreground")

        assertEquals(RaftSyncPullResult.Failed("invalid_cursor"), invalid)
        assertTrue(assertIs<RaftSyncPullResult.Failed>(invalid).needsFullRefetchFallback)
        assertNull(cursors.read(syncTestScope))

        cursors.write(syncTestScope, "c1.1.1")
        val unauthorized =
            engine(ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed("http_401")), RecordingSyncChangesSink())
                .pull(syncTestScope, trigger = "foreground")

        assertEquals(RaftSyncPullResult.Failed("http_401"), unauthorized)
        assertNull(cursors.read(syncTestScope))
    }

    @Test
    fun `a 408 or 429 keeps the cursor and asks for no fallback`() = runTest {
        listOf("http_408", "http_429").forEach { code ->
            cursors.write(syncTestScope, "c1.1.1")
            val result = engine(ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed(code)), RecordingSyncChangesSink())
                .pull(syncTestScope, trigger = "foreground")

            assertEquals(RaftSyncPullResult.Failed(code, cursorKept = true), result, code)
            assertFalse(assertIs<RaftSyncPullResult.Failed>(result).needsFullRefetchFallback, code)
            assertEquals("c1.1.1", cursors.read(syncTestScope), code)
        }
    }

    @Test
    fun `a cancelled or gate blocked page keeps the cursor without counting a failure against it`() = runTest {
        // #proj-mobile:#602: the app left the foreground mid-pull (or the reachability gate answered for
        // the request): the server said nothing, so two of them in a row must not forget the cursor.
        listOf(SYNC_CHANGES_FAILURE_CANCELLED, SYNC_CHANGES_FAILURE_GATE_BLOCKED, SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED).forEach { code ->
            cursors.write(syncTestScope, "c1.1.1")
            val engine = engine(ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed(code), RaftSyncChangesFetch.Failed(code)), RecordingSyncChangesSink())

            repeat(2) {
                val result = assertIs<RaftSyncPullResult.Failed>(engine.pull(syncTestScope, trigger = "foreground"))
                assertEquals(RaftSyncPullResult.Failed(code, cursorKept = true), result, code)
                assertFalse(result.needsFullRefetchFallback, code)
            }
            assertEquals("c1.1.1", cursors.read(syncTestScope), code)
            assertEquals(0, cursors.failures(syncTestScope), code)
        }
    }

    @Test
    fun `a real transport failure after a cancelled one is still the first failure on the cursor`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val engine =
            engine(
                ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed(SYNC_CHANGES_FAILURE_CANCELLED), RaftSyncChangesFetch.Failed("http_0")),
                RecordingSyncChangesSink(),
            )

        engine.pull(syncTestScope, trigger = "foreground")
        val result = assertIs<RaftSyncPullResult.Failed>(engine.pull(syncTestScope, trigger = "foreground"))

        assertTrue(result.cursorKept)
        assertEquals(1, cursors.failures(syncTestScope))
    }

    @Test
    fun `a client side failure with no cursor asks for no fallback and keeps no cursor`() = runTest {
        listOf(SYNC_CHANGES_FAILURE_CANCELLED, SYNC_CHANGES_FAILURE_GATE_BLOCKED, SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED).forEach { code ->
            val result =
                assertIs<RaftSyncPullResult.Failed>(
                    engine(ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed(code)), RecordingSyncChangesSink())
                        .pull(syncTestScope, trigger = "server_selected")
                )
            assertEquals(code, result.code)
            assertFalse(result.needsFullRefetchFallback, code)
            assertFalse(result.cursorKept, code)
            assertNull(cursors.read(syncTestScope), code)
            assertEquals(0, cursors.failures(syncTestScope), code)
        }
    }

    @Test
    fun `the outcome carries the transport facts of the page that failed with no answer`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val transport = RaftSyncFetchTransport(kind = "reset", reusedConnection = true)
        val outcome =
            engine(ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed("http_0", transport)), RecordingSyncChangesSink())
                .pullWithOutcome(syncTestScope, trigger = "foreground")

        assertEquals("http_0", assertIs<RaftSyncPullResult.Failed>(outcome.result).code)
        assertEquals(transport, outcome.failureTransport)
    }

    @Test
    fun `a multi page pull stores its cursor only once the whole pull is done`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val stored = mutableListOf<String?>()
        val sink =
            object : RaftSyncChangesSink {
                override suspend fun reloadSnapshots(scope: RaftSyncScope, snapshots: Set<RaftSyncSnapshot>, reason: String) = true

                override suspend fun apply(scope: RaftSyncScope, plan: RaftSyncApplyPlan) {
                    stored += cursors.read(scope)
                }
            }
        val api =
            ScriptedSyncChangesApi(
                syncPage(syncChangesBody("c1.2.1", hasMore = true, changes = listOf(syncDelete(2, "agent", "a-1")))),
                syncPage(syncChangesBody("c1.3.1", hasMore = true, changes = listOf(syncDelete(3, "agent", "a-2")))),
                RaftSyncChangesFetch.Failed("http_503"), // page 3 of 5
                // The next pull asks for pages 1 and 2 again, then finishes.
                syncPage(syncChangesBody("c1.2.1", hasMore = true, changes = listOf(syncDelete(2, "agent", "a-1")))),
                syncPage(syncChangesBody("c1.3.1", hasMore = true, changes = listOf(syncDelete(3, "agent", "a-2")))),
                syncPage(syncChangesBody("c1.4.1", hasMore = true, changes = listOf(syncDelete(4, "agent", "a-3")))),
                syncPage(syncChangesBody("c1.5.1", changes = listOf(syncDelete(5, "agent", "a-4")))),
            )
        val engine = engine(api, sink)

        val failed = assertIs<RaftSyncPullResult.Failed>(engine.pull(syncTestScope, trigger = "foreground"))
        assertTrue(failed.cursorKept)
        // Pages 1-2 were applied but not stored: the kept cursor still covers them.
        assertEquals("c1.1.1", cursors.read(syncTestScope))
        assertEquals(1, cursors.failures(syncTestScope))

        val synced = assertIs<RaftSyncPullResult.Synced>(engine.pull(syncTestScope, trigger = "foreground"))
        assertEquals(4, synced.pages)
        assertEquals(listOf<String?>("c1.1.1", "c1.2.1", "c1.3.1", "c1.1.1", "c1.2.1", "c1.3.1", "c1.4.1"), api.sinces)
        // Every page was applied while the stored cursor was still the one the pull started from.
        assertEquals(List<String?>(6) { "c1.1.1" }, stored)
        assertEquals("c1.5.1", cursors.read(syncTestScope))
        assertEquals(0, cursors.failures(syncTestScope))
    }

    @Test
    fun `a page failing after a first sync keeps the cursor the snapshots were taken at`() = runTest {
        val api =
            ScriptedSyncChangesApi(
                syncPage(syncChangesBody("c1.10.100")),
                RaftSyncChangesFetch.Failed("timeout"),
            )

        val result = assertIs<RaftSyncPullResult.Failed>(engine(api, RecordingSyncChangesSink()).pull(syncTestScope, trigger = "server_selected"))

        assertTrue(result.cursorKept)
        assertEquals("c1.10.100", cursors.read(syncTestScope))
    }

    @Test
    fun `switching the selected server stops the previous server pull between pages`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        var selectedServer = syncTestScope.serverId
        val sink =
            object : RaftSyncChangesSink {
                val applied = mutableListOf<RaftSyncApplyPlan>()

                override suspend fun reloadSnapshots(scope: RaftSyncScope, snapshots: Set<RaftSyncSnapshot>, reason: String) = true

                override suspend fun apply(scope: RaftSyncScope, plan: RaftSyncApplyPlan) {
                    applied += plan
                    selectedServer = "server-2" // the user switched while page 1 was applied
                }
            }
        val api =
            ScriptedSyncChangesApi(
                syncPage(syncChangesBody("c1.2.1", hasMore = true, changes = listOf(syncDelete(2, "agent", "a-1")))),
                syncPage(syncChangesBody("c1.3.1", changes = listOf(syncDelete(3, "agent", "a-2")))),
            )
        val engine =
            RaftSyncChangesEngine(api = api, cursors = cursors, sink = sink, isCurrent = { it.serverId == selectedServer })

        assertEquals(RaftSyncPullResult.Failed("scope_retired"), engine.pull(syncTestScope, trigger = "reconnect"))
        assertEquals(1, sink.applied.size)
        assertEquals(listOf<String?>("c1.1.1"), api.sinces)
        assertEquals("c1.1.1", cursors.read(syncTestScope))
    }

    @Test
    fun `a failed first snapshot keeps no cursor so the next pull starts over`() = runTest {
        val api = ScriptedSyncChangesApi(syncPage(syncChangesBody("c1.10.100")))
        val sink = RecordingSyncChangesSink(snapshotsSucceed = false)

        val result = engine(api, sink).pull(syncTestScope, trigger = "test")

        assertEquals(RaftSyncPullResult.Failed("snapshot_failed"), result)
        assertNull(cursors.read(syncTestScope))
    }

    @Test
    fun `hasMore pulls again at once with each page cursor`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val api =
            ScriptedSyncChangesApi(
                syncPage(syncChangesBody("c1.2.1.k", hasMore = true, changes = listOf(syncDelete(2, "machine", "m-1")))),
                syncPage(syncChangesBody("c1.3.1.k", hasMore = true, changes = listOf(syncDelete(3, "machine", "m-2")))),
                syncPage(syncChangesBody("c1.3.2")),
            )
        val sink = RecordingSyncChangesSink()

        val result = engine(api, sink).pull(syncTestScope, trigger = "test")

        assertEquals(listOf<String?>("c1.1.1", "c1.2.1.k", "c1.3.1.k"), api.sinces)
        assertEquals(2, sink.plans.size)
        assertEquals("c1.3.2", cursors.read(syncTestScope))
        assertEquals(3, assertIs<RaftSyncPullResult.Synced>(result).pages)
    }

    @Test
    fun `a pull stops at the page cap and keeps its cursor for the next trigger`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val api =
            ScriptedSyncChangesApi(
                syncPage(syncChangesBody("c1.2.1.k", hasMore = true)),
                syncPage(syncChangesBody("c1.3.1.k", hasMore = true)),
            )

        val result = engine(api, RecordingSyncChangesSink(), maxPages = 2).pull(syncTestScope, trigger = "test")

        val synced = assertIs<RaftSyncPullResult.Synced>(result)
        assertEquals(true, synced.truncated)
        assertTrue(synced.cursorAdvanced)
        // The provider goes on in a follow-up pull.
        assertTrue(synced.needsFollowUp)
        assertEquals("c1.3.1.k", cursors.read(syncTestScope))
    }

    @Test
    fun `a pull from a cursor first retakes what earlier reloads failed and a first sync does not`() = runTest {
        val log = mutableListOf<String>()
        val sink =
            object : RaftSyncChangesSink by RecordingSyncChangesSink(calls = log) {
                override suspend fun retakeFailedReloads(scope: RaftSyncScope) {
                    log += "retake"
                }
            }
        val api =
            ScriptedSyncChangesApi(
                syncPage(syncChangesBody("c1.10.100")),
                syncPage(syncChangesBody("c1.11.100")),
                syncPage(syncChangesBody("c1.12.100", changes = listOf(syncDelete(12, "agent", "a-1")))),
            )
        val engine = engine(api, sink)

        engine.pull(syncTestScope, trigger = "server_selected")
        assertEquals(listOf("snapshots:first_sync"), log)

        log.clear()
        engine.pull(syncTestScope, trigger = "foreground")
        assertEquals(listOf("retake", "apply"), log)
    }

    @Test
    fun `reset retakes the named snapshots and continues from the returned cursor`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val api =
            ScriptedSyncChangesApi(
                syncPage(syncChangesBody("c1.90.500", reset = """{"reason":"too_old","snapshots":["channels","agents"]}""")),
            )
        val sink = RecordingSyncChangesSink()

        val result = engine(api, sink).pull(syncTestScope, trigger = "test")

        assertEquals(listOf(setOf(RaftSyncSnapshot.Channels, RaftSyncSnapshot.Agents) to "reset_too_old"), sink.snapshotReloads)
        assertTrue(sink.plans.isEmpty())
        assertEquals("c1.90.500", cursors.read(syncTestScope))
        assertEquals("too_old", assertIs<RaftSyncPullResult.Synced>(result).resetReason)
    }

    @Test
    fun `a reset naming a snapshot this client does not know retakes every snapshot`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val api =
            ScriptedSyncChangesApi(syncPage(syncChangesBody("c1.90.500", reset = """{"reason":"forced","snapshots":["reactions"]}""")))
        val sink = RecordingSyncChangesSink()

        engine(api, sink).pull(syncTestScope, trigger = "test")

        assertEquals(listOf(RaftSyncSnapshot.All to "reset_forced"), sink.snapshotReloads)
        assertEquals("c1.90.500", cursors.read(syncTestScope))
    }

    @Test
    fun `a reset whose snapshots fail drops the cursor`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val api =
            ScriptedSyncChangesApi(syncPage(syncChangesBody("c1.90.500", reset = """{"reason":"forced","snapshots":["agents"]}""")))

        val result = engine(api, RecordingSyncChangesSink(snapshotsSucceed = false)).pull(syncTestScope, trigger = "test")

        assertEquals(RaftSyncPullResult.Failed("snapshot_failed"), result)
        assertNull(cursors.read(syncTestScope))
    }

    @Test
    fun `a pull for a retired binding applies and stores nothing`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        var current = true
        val api =
            object : RaftSyncChangesApi {
                override suspend fun changes(serverId: build.raft.app.model.ServerId, since: String?, limit: Int): RaftSyncChangesFetch {
                    current = false // signed out while the request was in flight
                    return syncPage(syncChangesBody("c1.2.1", changes = listOf(syncDelete(2, "agent", "a-1"))))
                }
            }
        val sink = RecordingSyncChangesSink()
        val engine = RaftSyncChangesEngine(api = api, cursors = cursors, sink = sink, isCurrent = { current })

        assertEquals(RaftSyncPullResult.Failed("scope_retired"), engine.pull(syncTestScope, trigger = "test"))
        assertTrue(sink.log.isEmpty())
        assertEquals("c1.1.1", cursors.read(syncTestScope))
    }

    @Test
    fun `a page coalesces to the newest change per entity and id`() {
        val plan =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.9.1",
                    changes =
                        listOf(
                            syncUpsert(1, "agent", "a-1", """{"id":"a-1","name":"old"}"""),
                            syncDelete(2, "agent", "a-2"),
                            syncUpsert(3, "agent", "a-1", """{"id":"a-1","name":"new"}"""),
                            syncUpsert(4, "agent", "a-2", """{"id":"a-2","name":"back"}"""),
                            syncDelete(5, "machine", "m-1"),
                            syncStale(6, "ch-1", 7),
                            syncStale(7, "ch-1", null),
                            syncStale(8, "ch-1", 5),
                            """{"seq":9,"entity":"sidebar_order","id":"server-1","op":"rebuilt"}""",
                        ),
                )
            )!!.changes.toSyncApplyPlan()

        assertEquals(listOf("a-1", "a-2"), plan.upsertsOf(RaftSyncRowEntity.Agent).keys.toList())
        assertEquals(JsonPrimitive("new"), plan.upsertsOf(RaftSyncRowEntity.Agent).getValue("a-1")["name"])
        assertTrue(plan.deletesOf(RaftSyncRowEntity.Agent).isEmpty())
        assertEquals(setOf("m-1"), plan.deletesOf(RaftSyncRowEntity.Machine))
        assertEquals(mapOf<String, Long?>("ch-1" to 7L), plan.staleConversations)
        assertEquals(setOf(RaftSyncSnapshot.SidebarOrder), plan.snapshots)
    }

    @Test
    fun `a removed scope drops the changes made under it before the removal`() {
        val plan =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.9.1",
                    changes =
                        listOf(
                            syncUpsert(1, "channel", "room-1", """{"id":"room-1"}"""),
                            syncUpsert(2, "channel_member", "room-1:user:u-2", """{"id":"u-2"}"""),
                            syncStale(3, "room-1", 4),
                            syncUpsert(4, "channel", "room-2", """{"id":"room-2"}"""),
                            syncScope(5, "channel", "room-1", "removed", syncChannelScopeSnapshots),
                            syncScope(6, "channel", "room-3", "added", syncChannelScopeSnapshots),
                        ),
                )
            )!!.changes.toSyncApplyPlan()

        assertEquals(setOf("room-2"), plan.upsertsOf(RaftSyncRowEntity.Channel).keys)
        assertTrue(plan.upsertsOf(RaftSyncRowEntity.ChannelMember).isEmpty())
        assertTrue(plan.staleConversations.isEmpty())
        assertEquals(listOf(RaftSyncChange.ScopeRemoved(5, RaftSyncScopeKind.Channel, "room-1")), plan.removedScopes)
        assertEquals(setOf("room-3"), plan.addedChannelIds)
        assertEquals(
            setOf(RaftSyncSnapshot.Channels, RaftSyncSnapshot.ChannelMembers, RaftSyncSnapshot.Inbox, RaftSyncSnapshot.Unread),
            plan.snapshots,
        )

        val serverGone =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.9.1",
                    changes = listOf(syncDelete(1, "agent", "a-1"), syncScope(2, "server", "server-1", "removed", syncAllSnapshotNames)),
                )
            )!!.changes.toSyncApplyPlan()
        assertTrue(serverGone.deletes.isEmpty())
        assertEquals(RaftSyncScopeKind.Server, serverGone.removedScopes.single().kind)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `pullWithOutcome records mutex wait and snapshot jitter timing breakdown`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val clock = TestTimeSource()
        val firstApiEntered = CompletableDeferred<Unit>()
        val releaseFirstApi = CompletableDeferred<Unit>()
        val logs = mutableListOf<String>()
        var calls = 0
        val api =
            RaftSyncChangesApi { _, _, _ ->
                calls += 1
                if (calls == 1) {
                    firstApiEntered.complete(Unit)
                    releaseFirstApi.await()
                    clock += 250.milliseconds
                    syncPage(syncChangesBody("c1.2.1"))
                } else {
                    clock += 80.milliseconds
                    syncPage(syncChangesBody("c1.3.1", reset = """{"reason":"too_old","snapshots":["agents"]}"""))
                }
            }
        val engine =
            RaftSyncChangesEngine(
                api = api,
                cursors = cursors,
                sink =
                    object : RaftSyncChangesSink {
                        override suspend fun reloadSnapshots(scope: RaftSyncScope, snapshots: Set<RaftSyncSnapshot>, reason: String): Boolean {
                            clock += 300.milliseconds
                            return true
                        }

                        override suspend fun apply(scope: RaftSyncScope, plan: RaftSyncApplyPlan) = Unit
                    },
                snapshotJitterDelay = { clock += 4_200.milliseconds },
                logger = { logs += it },
                timeSource = clock,
            )

        val first = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect") }
        firstApiEntered.await()

        val second = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        // Let the second coroutine reach mutex.withLock before the first finishes.
        runCurrent()
        releaseFirstApi.complete(Unit)

        val firstOutcome = first.await()
        val secondOutcome = second.await()

        assertIs<RaftSyncPullResult.Synced>(firstOutcome.result)
        assertEquals(0L, firstOutcome.timing.mutexWaitMillis)
        assertNull(firstOutcome.timing.mutexHolderTrigger)
        assertNull(firstOutcome.timing.mutexHolderBackgrounded)
        assertEquals(0L, firstOutcome.timing.snapshotJitterMillis)
        assertEquals(250L, firstOutcome.timing.pullDurationMillis)
        assertTrue(logs.first().contains("mutexWaitMs=0"))
        assertFalse(logs.first().contains("mutexHolderTrigger="))
        assertFalse(logs.first().contains("mutexHolderBg="))
        assertFalse(logs.first().contains("snapshotJitterMs="))

        val secondSynced = assertIs<RaftSyncPullResult.Synced>(secondOutcome.result)
        assertEquals("too_old", secondSynced.resetReason)
        assertEquals(250L, secondOutcome.timing.mutexWaitMillis)
        assertEquals("reconnect", secondOutcome.timing.mutexHolderTrigger)
        assertNull(secondOutcome.timing.mutexHolderBackgrounded)
        assertEquals(4_200L, secondOutcome.timing.snapshotJitterMillis)
        assertEquals(4_580L, secondOutcome.timing.pullDurationMillis)
        assertTrue(logs.last().contains("mutexWaitMs=250"))
        assertTrue(logs.last().contains("mutexHolderTrigger=reconnect"))
        assertFalse(logs.last().contains("mutexHolderBg="))
        assertTrue(logs.last().contains("snapshotJitterMs=4200"))
        assertTrue(logs.last().contains("durationMs=4580"))
    }

    @Test
    fun `pullWithOutcome preserves snapshot jitter timing when reset snapshot reload fails`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val clock = TestTimeSource()
        val api =
            RaftSyncChangesApi { _, _, _ ->
                clock += 60.milliseconds
                syncPage(syncChangesBody("c1.9.1", reset = """{"reason":"forced","snapshots":["agents"]}"""))
            }
        val engine =
            RaftSyncChangesEngine(
                api = api,
                cursors = cursors,
                sink =
                    object : RaftSyncChangesSink {
                        override suspend fun reloadSnapshots(scope: RaftSyncScope, snapshots: Set<RaftSyncSnapshot>, reason: String): Boolean {
                            clock += 140.milliseconds
                            return false
                        }

                        override suspend fun apply(scope: RaftSyncScope, plan: RaftSyncApplyPlan) = Unit
                    },
                snapshotJitterDelay = { clock += 3_000.milliseconds },
                timeSource = clock,
            )

        val outcome = engine.pullWithOutcome(syncTestScope, trigger = "foreground")

        assertEquals(RaftSyncPullResult.Failed("snapshot_failed"), outcome.result)
        assertEquals(0L, outcome.timing.mutexWaitMillis)
        assertEquals(3_000L, outcome.timing.snapshotJitterMillis)
        assertEquals(3_200L, outcome.timing.pullDurationMillis)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `foreground pull does not block behind reconnect snapshot jitter and reconnect adopts bootstrapped cursor`() = runTest {
        val clock = TestTimeSource()
        val reconnectJitterEntered = CompletableDeferred<Unit>()
        val releaseReconnectJitter = CompletableDeferred<Unit>()
        var calls = 0
        val api =
            RaftSyncChangesApi { _, since, _ ->
                calls += 1
                when {
                    since == null && calls == 1 -> syncPage(syncChangesBody("c1.10.100"))
                    since == null -> syncPage(syncChangesBody("c1.12.100"))
                    else -> syncPage(syncChangesBody(since))
                }
            }
        val sink = RecordingSyncChangesSink()
        val engine =
            RaftSyncChangesEngine(
                api = api,
                cursors = cursors,
                sink = sink,
                snapshotJitterDelay = {
                    reconnectJitterEntered.complete(Unit)
                    releaseReconnectJitter.await()
                    clock += 14_000.milliseconds
                },
                timeSource = clock,
            )

        val reconnect = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect", jitterSnapshots = true) }
        reconnectJitterEntered.await()

        // While reconnect is parked in its 14 s snapshot jitter sleep, foreground must acquire the
        // scope mutex immediately and finish first-sync bootstrap without waiting.
        val foregroundOutcome = engine.pullWithOutcome(syncTestScope, trigger = "foreground", jitterSnapshots = false)
        assertIs<RaftSyncPullResult.Synced>(foregroundOutcome.result)
        assertEquals(0L, foregroundOutcome.timing.mutexWaitMillis)
        assertEquals(0L, foregroundOutcome.timing.snapshotJitterMillis)
        assertEquals("c1.12.100", cursors.read(syncTestScope))
        assertEquals(1, sink.snapshotReloads.size)

        releaseReconnectJitter.complete(Unit)
        val reconnectOutcome = reconnect.await()
        val reconnectSynced = assertIs<RaftSyncPullResult.Synced>(reconnectOutcome.result)
        assertFalse(reconnectSynced.firstSync)
        assertEquals(14_000L, reconnectOutcome.timing.snapshotJitterMillis)
        // Reconnect adopted foreground's bootstrapped cursor instead of duplicating All snapshots or regressing cursor.
        assertEquals(1, sink.snapshotReloads.size)
        assertEquals("c1.12.100", cursors.read(syncTestScope))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `cancelling a pull parked in snapshot jitter releases scope mutex cleanly`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val jitterEntered = CompletableDeferred<Unit>()
        val neverRelease = CompletableDeferred<Unit>()
        var calls = 0
        val api =
            RaftSyncChangesApi { _, _, _ ->
                calls += 1
                if (calls == 1) {
                    syncPage(syncChangesBody("c1.5.1", reset = """{"reason":"too_old","snapshots":["agents"]}"""))
                } else {
                    syncPage(syncChangesBody("c1.2.1"))
                }
            }
        val engine =
            RaftSyncChangesEngine(
                api = api,
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                snapshotJitterDelay = {
                    jitterEntered.complete(Unit)
                    neverRelease.await()
                },
            )

        val cancelledPull = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect") }
        jitterEntered.await()
        cancelledPull.cancel()
        runCurrent()

        val nextOutcome = engine.pullWithOutcome(syncTestScope, trigger = "foreground")
        assertIs<RaftSyncPullResult.Synced>(nextOutcome.result)
        assertEquals("c1.2.1", cursors.read(syncTestScope))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `pullWithOutcome attributes foreground holder with mutexHolderBackgrounded false`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val clock = TestTimeSource()
        val firstApiEntered = CompletableDeferred<Unit>()
        val releaseFirstApi = CompletableDeferred<Unit>()
        val logs = mutableListOf<String>()
        val visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 1L, backgroundEntryCount = 0L)
        var calls = 0
        val engine =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, _, _ ->
                        calls += 1
                        if (calls == 1) {
                            firstApiEntered.complete(Unit)
                            releaseFirstApi.await()
                            clock += 300.milliseconds
                            syncPage(syncChangesBody("c1.2.1"))
                        } else {
                            clock += 40.milliseconds
                            syncPage(syncChangesBody("c1.3.1"))
                        }
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                logger = { logs += it },
                timeSource = clock,
                visibilitySnapshot = { visibility },
            )

        val holder = async { engine.pullWithOutcome(syncTestScope, trigger = "freshness_foreground") }
        firstApiEntered.await()
        val waiter = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        releaseFirstApi.complete(Unit)

        val holderOutcome = holder.await()
        val waiterOutcome = waiter.await()

        assertEquals(0L, holderOutcome.timing.mutexWaitMillis)
        assertNull(holderOutcome.timing.mutexHolderTrigger)
        assertNull(holderOutcome.timing.mutexHolderBackgrounded)

        assertEquals(300L, waiterOutcome.timing.mutexWaitMillis)
        assertEquals("freshness_foreground", waiterOutcome.timing.mutexHolderTrigger)
        assertEquals(false, waiterOutcome.timing.mutexHolderBackgrounded)
        assertTrue(logs.last().contains("mutexHolderTrigger=freshness_foreground mutexHolderBg=false"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `pullWithOutcome marks mutexHolderBackgrounded true when holder started in background crossed background or slept`() = runTest {
        // Case A: holder started while in background (e.g. silent-push realtime pull) and released after foreground return.
        cursors.write(syncTestScope, "c1.1.1")
        val clock = TestTimeSource()
        var visibility = RaftProcessVisibilitySnapshot(processForeground = false, generation = 2L, backgroundEntryCount = 1L)
        var deviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 1_000L, boottimeMs = 1_000L)
        var entered = CompletableDeferred<Unit>()
        var release = CompletableDeferred<Unit>()
        var apiCalls = 0
        val engine =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, _, _ ->
                        apiCalls += 1
                        if (apiCalls % 2 == 1) {
                            entered.complete(Unit)
                            release.await()
                            clock += 1_200.milliseconds
                            syncPage(syncChangesBody("c1.${apiCalls + 1}.1"))
                        } else {
                            clock += 50.milliseconds
                            syncPage(syncChangesBody("c1.${apiCalls + 1}.1"))
                        }
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                timeSource = clock,
                visibilitySnapshot = { visibility },
                deviceClockSnapshot = { deviceClock },
            )

        val bgStartHolder = async { engine.pullWithOutcome(syncTestScope, trigger = "realtime") }
        entered.await()
        visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 3L, backgroundEntryCount = 1L)
        val waiterA = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        release.complete(Unit)
        bgStartHolder.await()
        val outcomeA = waiterA.await()
        assertEquals(1_200L, outcomeA.timing.mutexWaitMillis)
        assertEquals("realtime", outcomeA.timing.mutexHolderTrigger)
        assertEquals(true, outcomeA.timing.mutexHolderBackgrounded)

        // Case B: holder started in foreground, crossed a background transition (backgroundEntryCount incremented),
        // and released after returning to foreground.
        entered = CompletableDeferred()
        release = CompletableDeferred()
        val crossedBgHolder = async { engine.pullWithOutcome(syncTestScope, trigger = "realtime") }
        entered.await()
        visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 5L, backgroundEntryCount = 2L)
        val waiterB = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        release.complete(Unit)
        crossedBgHolder.await()
        val outcomeB = waiterB.await()
        assertEquals(1_200L, outcomeB.timing.mutexWaitMillis)
        assertEquals("realtime", outcomeB.timing.mutexHolderTrigger)
        assertEquals(true, outcomeB.timing.mutexHolderBackgrounded)

        // Case C: foreground visibility unchanged, but device monotonic clock shows OS deep sleep >= 1 s.
        entered = CompletableDeferred()
        release = CompletableDeferred()
        val sleptHolder = async { engine.pullWithOutcome(syncTestScope, trigger = "realtime") }
        entered.await()
        deviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 1_500L, boottimeMs = 16_500L)
        val waiterC = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        release.complete(Unit)
        sleptHolder.await()
        val outcomeC = waiterC.await()
        assertEquals(1_200L, outcomeC.timing.mutexWaitMillis)
        assertEquals("realtime", outcomeC.timing.mutexHolderTrigger)
        assertEquals(true, outcomeC.timing.mutexHolderBackgrounded)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `pullWithOutcome attributes mutex wait on snapshot jitter relock`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val clock = TestTimeSource()
        val jitterEntered = CompletableDeferred<Unit>()
        val releaseJitter = CompletableDeferred<Unit>()
        val foregroundEntered = CompletableDeferred<Unit>()
        val releaseForeground = CompletableDeferred<Unit>()
        val visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 1L, backgroundEntryCount = 0L)
        var calls = 0
        val engine =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, _, _ ->
                        calls += 1
                        when (calls) {
                            1 -> syncPage(syncChangesBody("c1.2.1", reset = """{"reason":"too_old","snapshots":["agents"]}"""))
                            2 -> {
                                foregroundEntered.complete(Unit)
                                releaseForeground.await()
                                clock += 450.milliseconds
                                syncPage(syncChangesBody("c1.3.1"))
                            }
                            else -> syncPage(syncChangesBody("c1.4.1"))
                        }
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                snapshotJitterDelay = {
                    jitterEntered.complete(Unit)
                    releaseJitter.await()
                },
                timeSource = clock,
                visibilitySnapshot = { visibility },
            )

        val reconnect = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect") }
        jitterEntered.await()

        val foreground = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        foregroundEntered.await()

        // Let reconnect exit snapshot jitter and block trying to relock behind foreground.
        releaseJitter.complete(Unit)
        runCurrent()
        releaseForeground.complete(Unit)

        val foregroundOutcome = foreground.await()
        val reconnectOutcome = reconnect.await()

        assertEquals(0L, foregroundOutcome.timing.mutexWaitMillis)
        assertNull(foregroundOutcome.timing.mutexHolderTrigger)
        assertNull(foregroundOutcome.timing.mutexHolderBackgrounded)

        assertEquals(450L, reconnectOutcome.timing.mutexWaitMillis)
        assertEquals("foreground", reconnectOutcome.timing.mutexHolderTrigger)
        assertEquals(false, reconnectOutcome.timing.mutexHolderBackgrounded)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `pullWithOutcome attributes three-waiter FIFO queue to the longest blocking holder`() = runTest {
        // Order A: fast foreground (20 ms) -> slow background (15_000 ms) -> foreground waiter.
        cursors.write(syncTestScope, "c1.1.1")
        val clock = TestTimeSource()
        var visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 1L, backgroundEntryCount = 0L)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        var calls = 0
        val engineA =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, _, _ ->
                        calls += 1
                        when (calls) {
                            1 -> {
                                firstEntered.complete(Unit)
                                releaseFirst.await()
                                clock += 20.milliseconds
                                syncPage(syncChangesBody("c1.2.1"))
                            }
                            2 -> {
                                secondEntered.complete(Unit)
                                releaseSecond.await()
                                clock += 15_000.milliseconds
                                syncPage(syncChangesBody("c1.3.1"))
                            }
                            else -> syncPage(syncChangesBody("c1.4.1"))
                        }
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                timeSource = clock,
                visibilitySnapshot = { visibility },
            )

        val holderA1 = async { engineA.pullWithOutcome(syncTestScope, trigger = "freshness_foreground") }
        firstEntered.await()
        val waiterA2 = async { engineA.pullWithOutcome(syncTestScope, trigger = "realtime") }
        runCurrent()
        val waiterA3 = async { engineA.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        releaseFirst.complete(Unit)
        holderA1.await()
        secondEntered.await()
        // Holder 2 crosses background while holding the lock.
        visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 3L, backgroundEntryCount = 1L)
        releaseSecond.complete(Unit)
        waiterA2.await()
        val outcomeA3 = waiterA3.await()
        assertEquals(15_020L, outcomeA3.timing.mutexWaitMillis)
        assertEquals("realtime", outcomeA3.timing.mutexHolderTrigger)
        assertEquals(true, outcomeA3.timing.mutexHolderBackgrounded)

        // Order B: slow background (15_000 ms) -> fast foreground (20 ms) -> foreground waiter.
        val firstEnteredB = CompletableDeferred<Unit>()
        val releaseFirstB = CompletableDeferred<Unit>()
        val secondEnteredB = CompletableDeferred<Unit>()
        val releaseSecondB = CompletableDeferred<Unit>()
        var callsB = 0
        val engineB =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, _, _ ->
                        callsB += 1
                        when (callsB) {
                            1 -> {
                                firstEnteredB.complete(Unit)
                                releaseFirstB.await()
                                clock += 15_000.milliseconds
                                syncPage(syncChangesBody("c1.5.1"))
                            }
                            2 -> {
                                secondEnteredB.complete(Unit)
                                releaseSecondB.await()
                                clock += 20.milliseconds
                                syncPage(syncChangesBody("c1.6.1"))
                            }
                            else -> syncPage(syncChangesBody("c1.7.1"))
                        }
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                timeSource = clock,
                visibilitySnapshot = { visibility },
            )

        visibility = RaftProcessVisibilitySnapshot(processForeground = false, generation = 4L, backgroundEntryCount = 2L)
        val holderB1 = async { engineB.pullWithOutcome(syncTestScope, trigger = "realtime") }
        firstEnteredB.await()
        visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 5L, backgroundEntryCount = 2L)
        val waiterB2 = async { engineB.pullWithOutcome(syncTestScope, trigger = "freshness_foreground") }
        runCurrent()
        val waiterB3 = async { engineB.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        releaseFirstB.complete(Unit)
        holderB1.await()
        secondEnteredB.await()
        releaseSecondB.complete(Unit)
        waiterB2.await()
        val outcomeB3 = waiterB3.await()
        assertEquals(15_020L, outcomeB3.timing.mutexWaitMillis)
        assertEquals("realtime", outcomeB3.timing.mutexHolderTrigger)
        assertEquals(true, outcomeB3.timing.mutexHolderBackgrounded)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `cancelling a waiter blocked on scope mutex leaves lock and subsequent attribution clean`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val clock = TestTimeSource()
        val visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 1L, backgroundEntryCount = 0L)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        var calls = 0
        val engine =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, _, _ ->
                        calls += 1
                        if (calls == 1) {
                            firstEntered.complete(Unit)
                            releaseFirst.await()
                            clock += 600.milliseconds
                            syncPage(syncChangesBody("c1.2.1"))
                        } else {
                            syncPage(syncChangesBody("c1.3.1"))
                        }
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                timeSource = clock,
                visibilitySnapshot = { visibility },
            )

        val holder = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect") }
        firstEntered.await()
        val cancelledWaiter = async { engine.pullWithOutcome(syncTestScope, trigger = "freshness_foreground") }
        runCurrent()
        val survivingWaiter = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()

        cancelledWaiter.cancel()
        runCurrent()
        releaseFirst.complete(Unit)

        holder.await()
        val survivingOutcome = survivingWaiter.await()
        assertEquals(600L, survivingOutcome.timing.mutexWaitMillis)
        assertEquals("reconnect", survivingOutcome.timing.mutexHolderTrigger)
        assertEquals(false, survivingOutcome.timing.mutexHolderBackgrounded)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `pullWithOutcome handles unknown cold-start visibility sub-threshold clock skew and throwing probes`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val clock = TestTimeSource()
        var visibility: RaftProcessVisibilitySnapshot? =
            RaftProcessVisibilitySnapshot(processForeground = null, generation = 1L, backgroundEntryCount = 0L)
        var deviceClock: RaftDeviceMonotonicClockSnapshot? =
            RaftDeviceMonotonicClockSnapshot(uptimeMs = 1_000L, boottimeMs = 1_000L)
        var throwProbes = false
        var entered = CompletableDeferred<Unit>()
        var release = CompletableDeferred<Unit>()
        var calls = 0
        val engine =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, _, _ ->
                        calls += 1
                        if (calls % 2 == 1) {
                            entered.complete(Unit)
                            release.await()
                            clock += 200.milliseconds
                            syncPage(syncChangesBody("c1.${calls + 1}.1"))
                        } else {
                            syncPage(syncChangesBody("c1.${calls + 1}.1"))
                        }
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                timeSource = clock,
                visibilitySnapshot = {
                    if (throwProbes) error("probe_failed")
                    visibility
                },
                deviceClockSnapshot = {
                    if (throwProbes) error("clock_failed")
                    deviceClock
                },
            )

        // 1. Cold start unknown -> true must keep mutexHolderBackgrounded = null (not fabricate false).
        val h1 = async { engine.pullWithOutcome(syncTestScope, trigger = "server_selected") }
        entered.await()
        visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 2L, backgroundEntryCount = 0L)
        val w1 = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        release.complete(Unit)
        h1.await()
        val o1 = w1.await()
        assertEquals("server_selected", o1.timing.mutexHolderTrigger)
        assertNull(o1.timing.mutexHolderBackgrounded)

        // 2. Sub-threshold device clock skew (500 ms < 1_000 ms) stays mutexHolderBackgrounded = false.
        entered = CompletableDeferred()
        release = CompletableDeferred()
        val h2 = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect") }
        entered.await()
        deviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 1_200L, boottimeMs = 1_700L)
        val w2 = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        release.complete(Unit)
        h2.await()
        val o2 = w2.await()
        assertEquals("reconnect", o2.timing.mutexHolderTrigger)
        assertEquals(false, o2.timing.mutexHolderBackgrounded)

        // 3. Throwing telemetry probes never fail a pull or leak the mutex.
        throwProbes = true
        entered = CompletableDeferred()
        release = CompletableDeferred()
        val h3 = async { engine.pullWithOutcome(syncTestScope, trigger = "realtime") }
        entered.await()
        val w3 = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        release.complete(Unit)
        assertIs<RaftSyncPullResult.Synced>(h3.await().result)
        val o3 = w3.await()
        assertIs<RaftSyncPullResult.Synced>(o3.result)
        assertEquals(200L, o3.timing.mutexWaitMillis)
        assertEquals("realtime", o3.timing.mutexHolderTrigger)
        assertNull(o3.timing.mutexHolderBackgrounded)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `pullWithOutcome sums initial and relock waits and attributes to the longer blocker`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val clock = TestTimeSource()
        var visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 1L, backgroundEntryCount = 0L)
        val initialHolderEntered = CompletableDeferred<Unit>()
        val releaseInitialHolder = CompletableDeferred<Unit>()
        val jitterEntered = CompletableDeferred<Unit>()
        val releaseJitter = CompletableDeferred<Unit>()
        val relockHolderEntered = CompletableDeferred<Unit>()
        val releaseRelockHolder = CompletableDeferred<Unit>()
        var calls = 0
        val engine =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, _, _ ->
                        calls += 1
                        when (calls) {
                            1 -> {
                                initialHolderEntered.complete(Unit)
                                releaseInitialHolder.await()
                                clock += 100.milliseconds
                                syncPage(syncChangesBody("c1.2.1"))
                            }
                            2 -> syncPage(syncChangesBody("c1.3.1", reset = """{"reason":"too_old","snapshots":["agents"]}"""))
                            3 -> {
                                relockHolderEntered.complete(Unit)
                                releaseRelockHolder.await()
                                clock += 900.milliseconds
                                syncPage(syncChangesBody("c1.4.1"))
                            }
                            else -> syncPage(syncChangesBody("c1.5.1"))
                        }
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                snapshotJitterDelay = {
                    jitterEntered.complete(Unit)
                    releaseJitter.await()
                },
                timeSource = clock,
                visibilitySnapshot = { visibility },
            )

        // Initial blocker (100 ms, foreground) delays the pull.
        val initialHolder = async { engine.pullWithOutcome(syncTestScope, trigger = "freshness_foreground") }
        initialHolderEntered.await()
        val trackedPull = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        releaseInitialHolder.complete(Unit)
        initialHolder.await()

        // Tracked pull hits reset and parks in snapshot jitter; a longer background holder takes the mutex.
        jitterEntered.await()
        visibility = RaftProcessVisibilitySnapshot(processForeground = false, generation = 2L, backgroundEntryCount = 1L)
        val relockHolder = async { engine.pullWithOutcome(syncTestScope, trigger = "realtime") }
        relockHolderEntered.await()
        visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 3L, backgroundEntryCount = 1L)
        releaseJitter.complete(Unit)
        runCurrent()
        releaseRelockHolder.complete(Unit)

        relockHolder.await()
        val trackedOutcome = trackedPull.await()
        assertEquals(1_000L, trackedOutcome.timing.mutexWaitMillis)
        assertEquals("realtime", trackedOutcome.timing.mutexHolderTrigger)
        assertEquals(true, trackedOutcome.timing.mutexHolderBackgrounded)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `foreground pull preempts stale background reconnect and transient_retry holders without dropping cursor`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val clock = TestTimeSource()
        var visibility = RaftProcessVisibilitySnapshot(processForeground = false, generation = 1L, backgroundEntryCount = 1L)
        var deviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 1_000L, boottimeMs = 1_000L)
        val logs = mutableListOf<String>()
        var entered = CompletableDeferred<Unit>()
        var cancelledCalls = 0
        var calls = 0
        val engine =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, _, _ ->
                        calls += 1
                        if (calls % 2 == 1) {
                            entered.complete(Unit)
                            try {
                                CompletableDeferred<Unit>().await()
                                error("unreachable")
                            } catch (cancellation: CancellationException) {
                                cancelledCalls += 1
                                throw cancellation
                            }
                        } else {
                            clock += 30.milliseconds
                            syncPage(syncChangesBody("c1.${calls + 1}.1"))
                        }
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                logger = { logs += it },
                timeSource = clock,
                visibilitySnapshot = { visibility },
                deviceClockSnapshot = { deviceClock },
            )

        // 1. reconnect started in background: foreground preempts immediately without clearing cursor or fallback.
        val bgReconnect = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect") }
        entered.await()
        visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 2L, backgroundEntryCount = 1L)
        val fgOutcome1 = engine.pullWithOutcome(syncTestScope, trigger = "foreground")
        val reconnectOutcome1 = bgReconnect.await()
        assertEquals(1, cancelledCalls)
        assertIs<RaftSyncPullResult.Synced>(fgOutcome1.result)
        assertEquals(0L, fgOutcome1.timing.mutexWaitMillis)
        val preempted1 = assertIs<RaftSyncPullResult.Failed>(reconnectOutcome1.result)
        assertEquals(RaftSyncPullResult.Failed.PREEMPTED, preempted1.code)
        assertFalse(preempted1.cursorKept)
        assertFalse(preempted1.needsFullRefetchFallback)
        assertEquals(false, reconnectOutcome1.firstSync)
        assertEquals("c1.3.1", cursors.read(syncTestScope))
        assertTrue(logs.any { it.contains("sync_changes_preempt") && it.contains("preemptedTrigger=reconnect role=holder") })

        // 2. transient_retry crossed a background transition: foreground preempts cleanly.
        entered = CompletableDeferred()
        val crossedRetry = async { engine.pullWithOutcome(syncTestScope, trigger = "transient_retry") }
        entered.await()
        visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 4L, backgroundEntryCount = 2L)
        val fgOutcome2 = engine.pullWithOutcome(syncTestScope, trigger = "foreground")
        val retryOutcome = crossedRetry.await()
        assertEquals(2, cancelledCalls)
        assertIs<RaftSyncPullResult.Synced>(fgOutcome2.result)
        val preempted2 = assertIs<RaftSyncPullResult.Failed>(retryOutcome.result)
        assertEquals(RaftSyncPullResult.Failed.PREEMPTED, preempted2.code)
        assertFalse(preempted2.needsFullRefetchFallback)
        assertEquals("c1.5.1", cursors.read(syncTestScope))
        assertTrue(logs.any { it.contains("sync_changes_preempt") && it.contains("preemptedTrigger=transient_retry role=holder") })

        // 3. reconnect crossed OS deep sleep (>= 1 s): foreground preempts cleanly.
        entered = CompletableDeferred()
        val sleptReconnect = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect") }
        entered.await()
        deviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 1_200L, boottimeMs = 14_200L)
        val fgOutcome3 = engine.pullWithOutcome(syncTestScope, trigger = "foreground")
        val sleptOutcome = sleptReconnect.await()
        assertEquals(3, cancelledCalls)
        assertIs<RaftSyncPullResult.Synced>(fgOutcome3.result)
        assertEquals(RaftSyncPullResult.Failed(RaftSyncPullResult.Failed.PREEMPTED), sleptOutcome.result)
        assertEquals("c1.7.1", cursors.read(syncTestScope))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `foreground pull does not preempt fresh foreground reconnect and still preempts queued stale background reconnect`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val clock = TestTimeSource()
        var visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 1L, backgroundEntryCount = 0L)
        val fgReconnectEntered = CompletableDeferred<Unit>()
        val releaseFgReconnect = CompletableDeferred<Unit>()
        val freshnessEntered = CompletableDeferred<Unit>()
        val releaseFreshness = CompletableDeferred<Unit>()
        var calls = 0
        val engine =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, _, _ ->
                        val callNo = ++calls
                        when (callNo) {
                            1 -> {
                                fgReconnectEntered.complete(Unit)
                                releaseFgReconnect.await()
                                clock += 200.milliseconds
                                syncPage(syncChangesBody("c1.2.1"))
                            }
                            2 -> syncPage(syncChangesBody("c1.3.1"))
                            3 -> {
                                freshnessEntered.complete(Unit)
                                releaseFreshness.await()
                                clock += 150.milliseconds
                                syncPage(syncChangesBody("c1.4.1"))
                            }
                            else -> syncPage(syncChangesBody("c1.${callNo + 1}.1"))
                        }
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                timeSource = clock,
                visibilitySnapshot = { visibility },
            )

        // Fresh foreground reconnect must NOT be preempted.
        val freshReconnect = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect") }
        fgReconnectEntered.await()
        val fgWaiter = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        releaseFgReconnect.complete(Unit)
        assertIs<RaftSyncPullResult.Synced>(freshReconnect.await().result)
        val fgWaiterOutcome = fgWaiter.await()
        assertIs<RaftSyncPullResult.Synced>(fgWaiterOutcome.result)
        assertEquals(200L, fgWaiterOutcome.timing.mutexWaitMillis)
        assertEquals("reconnect", fgWaiterOutcome.timing.mutexHolderTrigger)
        assertEquals(false, fgWaiterOutcome.timing.mutexHolderBackgrounded)

        // Queued stale background reconnect waiting behind freshness_foreground IS preempted before acquiring lock.
        val holder = async { engine.pullWithOutcome(syncTestScope, trigger = "freshness_foreground") }
        freshnessEntered.await()
        visibility = RaftProcessVisibilitySnapshot(processForeground = false, generation = 2L, backgroundEntryCount = 1L)
        val queuedBgReconnect = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect") }
        runCurrent()
        visibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 3L, backgroundEntryCount = 1L)
        val incomingFg = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        releaseFreshness.complete(Unit)

        assertIs<RaftSyncPullResult.Synced>(holder.await().result)
        val queuedOutcome = queuedBgReconnect.await()
        assertEquals(RaftSyncPullResult.Failed(RaftSyncPullResult.Failed.PREEMPTED), queuedOutcome.result)
        assertNull(queuedOutcome.firstSync)
        assertIs<RaftSyncPullResult.Synced>(incomingFg.await().result)
        // Only 4 API calls total (freshReconnect, fgWaiter, freshness_foreground, incomingFg): queued reconnect never ran.
        assertEquals(4, calls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `outer cancellation of a background reconnect still propagates CancellationException`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val entered = CompletableDeferred<Unit>()
        val engine =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, _, _ ->
                        entered.complete(Unit)
                        CompletableDeferred<Unit>().await()
                        error("unreachable")
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                visibilitySnapshot = { RaftProcessVisibilitySnapshot(processForeground = false, generation = 1L, backgroundEntryCount = 1L) },
            )
        val job = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect") }
        entered.await()
        job.cancel()
        assertFailsWith<CancellationException> { job.await() }
    }

    @Test
    fun `pullWithOutcome reports firstSync accurately on failed pulls`() = runTest {
        val logs = mutableListOf<String>()

        // 1. No cursor -> initial fetch fails: firstSync = true.
        val firstFetchFailEngine =
            RaftSyncChangesEngine(
                api = ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed("timeout")),
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                logger = { logs += it },
            )
        val firstFetchFail = firstFetchFailEngine.pullWithOutcome(syncTestScope, trigger = "foreground")
        assertEquals(RaftSyncPullResult.Failed("timeout"), firstFetchFail.result)
        assertEquals(true, firstFetchFail.firstSync)
        assertTrue(logs.last().contains("result=failed code=timeout cursorKept=false firstSync=true"))

        // 2. No cursor -> snapshot reload fails: firstSync = true.
        val snapshotFailSink =
            object : RaftSyncChangesSink {
                override suspend fun reloadSnapshots(scope: RaftSyncScope, snapshots: Set<RaftSyncSnapshot>, reason: String): Boolean = false
                override suspend fun apply(scope: RaftSyncScope, plan: RaftSyncApplyPlan) = Unit
            }
        val snapshotFailEngine =
            RaftSyncChangesEngine(
                api = ScriptedSyncChangesApi(syncPage(syncChangesBody("c1.10.1"))),
                cursors = cursors,
                sink = snapshotFailSink,
                logger = { logs += it },
            )
        val snapshotFail = snapshotFailEngine.pullWithOutcome(syncTestScope, trigger = "foreground")
        assertEquals(RaftSyncPullResult.Failed("snapshot_failed"), snapshotFail.result)
        assertEquals(true, snapshotFail.firstSync)
        assertTrue(logs.last().contains("firstSync=true"))

        // 3. Stored cursor -> incremental pull fails: firstSync = false.
        cursors.write(syncTestScope, "c1.20.1")
        val incrementalFailEngine =
            RaftSyncChangesEngine(
                api = ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed("timeout")),
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                logger = { logs += it },
            )
        val incrementalFail = incrementalFailEngine.pullWithOutcome(syncTestScope, trigger = "foreground")
        assertEquals(RaftSyncPullResult.Failed("timeout", cursorKept = true), incrementalFail.result)
        assertEquals(false, incrementalFail.firstSync)
        assertTrue(logs.last().contains("result=failed code=timeout cursorKept=true firstSync=false"))

        // 4. Stored cursor -> invalid_cursor triggers re-bootstrap which then fails: firstSync = true.
        val rebootstrapFailEngine =
            RaftSyncChangesEngine(
                api = ScriptedSyncChangesApi(RaftSyncChangesFetch.InvalidCursor, RaftSyncChangesFetch.Failed("http_503")),
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
                logger = { logs += it },
            )
        val rebootstrapFail = rebootstrapFailEngine.pullWithOutcome(syncTestScope, trigger = "foreground")
        assertEquals(RaftSyncPullResult.Failed("http_503"), rebootstrapFail.result)
        assertEquals(true, rebootstrapFail.firstSync)
        assertTrue(logs.last().contains("firstSync=true"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `cursor clear on failure completes before releasing scope mutex to a waiting pull`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val firstApiEntered = CompletableDeferred<Unit>()
        val releaseFirstApi = CompletableDeferred<Unit>()
        var calls = 0
        val observedSince = mutableListOf<String?>()
        val engine =
            RaftSyncChangesEngine(
                api =
                    RaftSyncChangesApi { _, since, _ ->
                        observedSince += since
                        calls += 1
                        when (calls) {
                            1 -> {
                                firstApiEntered.complete(Unit)
                                releaseFirstApi.await()
                                RaftSyncChangesFetch.Failed("http_401")
                            }
                            2 -> syncPage(syncChangesBody("c1.50.1"))
                            else -> syncPage(syncChangesBody("c1.51.1"))
                        }
                    },
                cursors = cursors,
                sink = RecordingSyncChangesSink(),
            )

        val failingPull = async { engine.pullWithOutcome(syncTestScope, trigger = "reconnect") }
        firstApiEntered.await()
        val waitingForeground = async { engine.pullWithOutcome(syncTestScope, trigger = "foreground") }
        runCurrent()
        releaseFirstApi.complete(Unit)

        assertEquals(RaftSyncPullResult.Failed("http_401"), failingPull.await().result)
        val fgSynced = assertIs<RaftSyncPullResult.Synced>(waitingForeground.await().result)
        assertTrue(fgSynced.firstSync)
        assertEquals(listOf("c1.1.1", null, "c1.50.1"), observedSince)
        assertEquals("c1.51.1", cursors.read(syncTestScope))
    }
}
