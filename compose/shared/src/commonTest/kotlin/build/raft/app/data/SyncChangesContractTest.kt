package build.raft.app.data

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `GET /api/sync/changes` parsing against botiverse/slock 0d030e341 (PR #11459) shapes. */
class SyncChangesContractTest {
    @Test
    fun `first call without since is the current cursor and nothing else`() {
        val page = parseSyncChangesPage("""{"cursor":"c1.42.900","hasMore":false,"changes":[],"reset":null}""")!!
        assertEquals("c1.42.900", page.cursor)
        assertEquals(false, page.hasMore)
        assertTrue(page.changes.isEmpty())
        assertNull(page.reset)
    }

    @Test
    fun `row upserts and deletes keep the list row and the server order`() {
        val page =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.9.900.k",
                    hasMore = true,
                    changes =
                        listOf(
                            syncUpsert(3, "channel", "ch-1", """{"id":"ch-1","name":"general","type":"channel"}"""),
                            syncUpsert(4, "channel_member", "ch-1:agent:a-1", """{"id":"a-1","name":"bot"}"""),
                            syncUpsert(5, "server_member", "u-2", """{"userId":"u-2","name":"Ann","role":"member"}"""),
                            syncUpsert(6, "agent", "a-1", """{"id":"a-1","name":"bot","status":"active"}"""),
                            syncUpsert(7, "machine", "m-1", """{"id":"m-1","name":"Mac","status":"online"}"""),
                            syncUpsert(8, "sidebar_order", "server-1", """{"channelOrder":["ch-1"]}"""),
                            syncUpsert(9, "server_order", "user-1", """{"serverOrder":["server-1"]}"""),
                            syncDelete(10, "agent", "a-2"),
                        ),
                )
            )!!
        assertEquals(true, page.hasMore)
        assertEquals(listOf(3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L), page.changes.map { it.seq })
        val entities = page.changes.filterIsInstance<RaftSyncChange.Upsert>().map { it.entity }
        assertEquals(
            listOf(
                RaftSyncRowEntity.Channel,
                RaftSyncRowEntity.ChannelMember,
                RaftSyncRowEntity.ServerMember,
                RaftSyncRowEntity.Agent,
                RaftSyncRowEntity.Machine,
                RaftSyncRowEntity.SidebarOrder,
                RaftSyncRowEntity.ServerOrder,
            ),
            entities,
        )
        val channel = page.changes.first() as RaftSyncChange.Upsert
        assertEquals("ch-1", channel.id)
        assertEquals(JsonPrimitive("general"), channel.row["name"])
        assertEquals(RaftSyncChange.Delete(10, RaftSyncRowEntity.Agent, "a-2"), page.changes.last())
    }

    @Test
    fun `conversation stale carries its read position or null`() {
        val page =
            parseSyncChangesPage(
                syncChangesBody(cursor = "c1.2.1", changes = listOf(syncStale(1, "ch-1", 7), syncStale(2, "th-1", null)))
            )!!
        assertEquals(
            listOf(
                RaftSyncChange.ConversationStale(1, "ch-1", 7),
                RaftSyncChange.ConversationStale(2, "th-1", null),
            ),
            page.changes,
        )
    }

    @Test
    fun `scope added and removed name the channel or server and its snapshots`() {
        val page =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.3.1",
                    changes =
                        listOf(
                            syncScope(1, "channel", "room-1", "added", syncChannelScopeSnapshots),
                            syncScope(2, "channel", "room-1", "removed", syncChannelScopeSnapshots),
                            syncScope(3, "server", "server-1", "added", syncAllSnapshotNames),
                        ),
                )
            )!!
        assertEquals(
            RaftSyncChange.ScopeAdded(
                1,
                RaftSyncScopeKind.Channel,
                "room-1",
                setOf(RaftSyncSnapshot.Channels, RaftSyncSnapshot.ChannelMembers, RaftSyncSnapshot.Inbox, RaftSyncSnapshot.Unread),
            ),
            page.changes[0],
        )
        assertEquals(RaftSyncChange.ScopeRemoved(2, RaftSyncScopeKind.Channel, "room-1"), page.changes[1])
        assertEquals(RaftSyncSnapshot.All, (page.changes[2] as RaftSyncChange.ScopeAdded).snapshots)
    }

    @Test
    fun `a message change carries the message list row and has no snapshot to retake`() {
        val page =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.5.1",
                    changes =
                        listOf(
                            syncUpsert(1, "message", "m1", messageCardRowJson()),
                            """{"seq":2,"entity":"message","id":"m1","op":"archived"}""",
                        ),
                )
            )!!
        assertEquals(0, page.skippedUnknownEntities, "1.19.0 skipped it; this client reads it")
        val upsert = assertIs<RaftSyncChange.Upsert>(page.changes[0])
        assertEquals(RaftSyncRowEntity.Message, upsert.entity)
        assertEquals(JsonPrimitive("Raft App 1.19.0 (11900001) · Ready for testing"), upsert.row["content"])
        // An op this client doesn't know retakes nothing: there is no message snapshot.
        assertEquals(RaftSyncChange.Resnapshot(2, "message", "archived", emptySet()), page.changes[1])
    }

    @Test
    fun `an unknown entity is skipped and counted`() {
        val logs = mutableListOf<String>()
        val page =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.2.1",
                    changes = listOf(syncUpsert(1, "reaction", "r-1", "{}"), syncDelete(2, "machine", "m-1")),
                ),
                diagnostics = logs::add,
            )!!
        assertEquals(listOf<RaftSyncChange>(RaftSyncChange.Delete(2, RaftSyncRowEntity.Machine, "m-1")), page.changes)
        assertEquals(1, page.skippedUnknownEntities)
        assertEquals(listOf("projection_value_unknown source=sync_changes field=entity value=reaction action=dropped"), logs)
    }

    @Test
    fun `a known entity with an unknown op retakes that entity snapshot`() {
        val page =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.4.1",
                    changes =
                        listOf(
                            """{"seq":1,"entity":"agent","id":"a-1","op":"archived"}""",
                            """{"seq":2,"entity":"conversation","id":"ch-1","op":"muted"}""",
                            """{"seq":3,"entity":"scope","id":"x-1","op":"added","scopeKind":"workspace","snapshots":["agents"]}""",
                            """{"seq":4,"entity":"scope","id":"ch-1","op":"paused","scopeKind":"channel","snapshots":[]}""",
                        ),
                )
            )!!
        val resnapshots = page.changes.map { assertIs<RaftSyncChange.Resnapshot>(it).snapshots }
        assertEquals(
            listOf(setOf(RaftSyncSnapshot.Agents), RaftSyncConversationSnapshots, setOf(RaftSyncSnapshot.Agents), RaftSyncSnapshot.All),
            resnapshots,
        )
    }

    @Test
    fun `reset lists the snapshots to retake and an unknown name retakes all`() {
        val page =
            parseSyncChangesPage(
                syncChangesBody(cursor = "c1.50.1000", reset = """{"reason":"too_old","snapshots":["channels","agents"]}""")
            )!!
        assertEquals(RaftSyncReset("too_old", setOf(RaftSyncSnapshot.Channels, RaftSyncSnapshot.Agents)), page.reset)
        // A snapshot a newer server added: skipping it would move the cursor past data never reloaded.
        val newer =
            parseSyncChangesPage(
                syncChangesBody(cursor = "c1.50.1000", reset = """{"reason":"too_old","snapshots":["channels","reactions"]}""")
            )!!
        assertEquals(RaftSyncReset("too_old", RaftSyncSnapshot.All), newer.reset)
        // A guest's reset leaves out what its endpoints refuse (no machines, no server_members).
        val guest =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.50.1000",
                    reset = """{"reason":"forced","snapshots":[${syncAllSnapshotNames.filterNot { it == "machines" || it == "server_members" }.joinToString(",") { "\"$it\"" }}]}""",
                )
            )!!
        assertEquals(RaftSyncSnapshot.All - RaftSyncSnapshot.Machines - RaftSyncSnapshot.ServerMembers, guest.reset!!.snapshots)
    }

    @Test
    fun `contract mismatches are rejected`() {
        listOf(
            """{"hasMore":false,"changes":[],"reset":null}""",
            """{"cursor":"c1.1.1","changes":[],"reset":null}""",
            """{"cursor":"","hasMore":false,"changes":[],"reset":null}""",
            syncChangesBody(cursor = "c1.1.1", changes = listOf("""{"entity":"agent","id":"a-1","op":"delete"}""")),
            syncChangesBody(cursor = "c1.1.1", changes = listOf("""{"seq":1,"entity":"agent","id":"a-1","op":"upsert"}""")),
            "not json",
        ).forEach { body -> assertNull(parseSyncChangesPage(body), body) }
    }

    @Test
    fun `http answers map to a page an invalid cursor or a failure`() {
        assertIs<RaftSyncChangesFetch.Page>(syncChangesFetchOf(HomeNetworkResponse(200, syncChangesBody("c1.1.1"))))
        assertEquals(
            RaftSyncChangesFetch.InvalidCursor,
            syncChangesFetchOf(
                HomeNetworkResponse(400, null, """{"error":"since must be a cursor this endpoint returned","code":"invalid_cursor"}""")
            ),
        )
        assertEquals(
            RaftSyncChangesFetch.Failed("http_400"),
            syncChangesFetchOf(HomeNetworkResponse(400, null, """{"error":"limit must be a positive integer","code":"invalid_limit"}""")),
        )
        assertEquals(RaftSyncChangesFetch.Failed("http_500"), syncChangesFetchOf(HomeNetworkResponse(500, null)))
        assertEquals(RaftSyncChangesFetch.Failed("contract_mismatch"), syncChangesFetchOf(HomeNetworkResponse(200, "{}")))
    }

    // #proj-mobile:#602: a request that never got the network's answer is not `http_0`.
    @Test
    fun `a request retired at a visibility edge maps to cancelled`() {
        val fetch =
            syncChangesFetchOf(
                HomeNetworkResponse(
                    code = 0,
                    bodyText = null,
                    errorBodyText = "network_request_lifecycle_retired",
                    transportDiagnostics =
                        "engine=ktor_darwin status=none kind=CANCELLED rawCode=CANCELED detail=lifecycle_retired " +
                            "requestGeneration=3 lifecycleGeneration=4 methodClass=read outcome=cancelled replay=false",
                )
            )
        assertEquals(RaftSyncChangesFetch.Failed(SYNC_CHANGES_FAILURE_CANCELLED), fetch)
    }

    @Test
    fun `a platform cancelled task maps to cancelled`() {
        val fetch =
            syncChangesFetchOf(
                HomeNetworkResponse(
                    code = 0,
                    bodyText = null,
                    errorBodyText = "network_cancelled: Exception in http request: Error Domain=NSURLErrorDomain Code=-999 \"cancelled\"",
                    transportDiagnostics = "engine=ktor_darwin status=none kind=CANCELLED rawCode=none detail=reason=DarwinHttpRequestException",
                )
            )
        assertEquals(RaftSyncChangesFetch.Failed(SYNC_CHANGES_FAILURE_CANCELLED), fetch)
    }

    @Test
    fun `a reachability gate answer maps to gate_blocked`() {
        val fetch =
            syncChangesFetchOf(
                HomeNetworkResponse(
                    code = 0,
                    bodyText = null,
                    errorBodyText = "network_connect: Could not connect to the server.",
                    transportDiagnostics = "engine=reachability_gate status=none kind=CONNECT gate=open retryInMs=800 epoch=0",
                )
            )
        assertEquals(SYNC_CHANGES_FAILURE_GATE_BLOCKED, assertIs<RaftSyncChangesFetch.Failed>(fetch).code)
    }

    @Test
    fun `a connection lost on a reused connection stays http_0 and carries its transport facts`() {
        val fetch =
            assertIs<RaftSyncChangesFetch.Failed>(
                syncChangesFetchOf(
                    HomeNetworkResponse(
                        code = 0,
                        bodyText = null,
                        errorBodyText =
                            "network_error: Exception in http request: Error Domain=NSURLErrorDomain Code=-1005 " +
                                "\"The network connection was lost.\"",
                        transportDiagnostics =
                            "engine=ktor_darwin status=none kind=UNKNOWN rawCode=none " +
                                "detail=reason=DarwinHttpRequestException_detail=Error_Domain=NSURLErrorDomain_Code=-1005 " +
                                "protocol=none bodyBytes=0 totalMs=12 reusedConnection=true",
                    )
                )
            )
        assertEquals("http_0", fetch.code)
        assertEquals(RaftSyncFetchTransport(kind = "reset", reusedConnection = true), fetch.transport)
    }

    @Test
    fun `a transport timeout stays timeout and carries its transport facts`() {
        val fetch =
            assertIs<RaftSyncChangesFetch.Failed>(
                syncChangesFetchOf(
                    HomeNetworkResponse(
                        code = 0,
                        bodyText = null,
                        errorBodyText = "network_timeout: Request timeout has expired",
                        transportDiagnostics = "engine=ktor_okhttp status=none kind=TIMEOUT rawCode=none detail=timeout reusedConnection=false",
                    )
                )
            )
        assertEquals("timeout", fetch.code)
        assertEquals(RaftSyncFetchTransport(kind = "timeout", reusedConnection = false), fetch.transport)
    }

    @Test
    fun `a request answered by a failed proactive refresh maps to auth_refresh_failed and was not sent`() {
        val fetch =
            assertIs<RaftSyncChangesFetch.Failed>(
                syncChangesFetchOf(
                    HomeNetworkResponse(
                        code = 0,
                        bodyText = null,
                        errorBodyText = "network_timeout",
                        transportDiagnostics =
                            "engine=auth_refresh status=none kind=AUTH_REFRESH detail=proactive_refresh_failed " +
                                "refreshFailure=cancelled reusedConnection=true refreshContract=refresh_replay_window_elapsed",
                    )
                )
            )
        assertEquals(SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED, fetch.code)
        // Why the refresh got no reply is the transport fact (AndyLok's stuck auth/refresh case).
        assertEquals(
            RaftSyncFetchTransport(kind = "cancelled", reusedConnection = true, notSentReason = SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED),
            fetch.transport,
        )
    }

    @Test
    fun `a request whose refresh after a 401 failed was answered and stays a counted failure`() {
        val fetch =
            assertIs<RaftSyncChangesFetch.Failed>(
                syncChangesFetchOf(
                    HomeNetworkResponse(
                        code = 0,
                        bodyText = null,
                        errorBodyText = "network_timeout",
                        transportDiagnostics =
                            "engine=auth_refresh status=none kind=AUTH_REFRESH detail=refresh_after_401_failed " +
                                "refreshFailure=timeout refreshContract=none",
                    )
                )
            )
        assertEquals("timeout", fetch.code)
        assertTrue(isTransientSyncChangesFailure(fetch.code))
        assertEquals(RaftSyncFetchTransport(kind = "timeout", reusedConnection = null), fetch.transport)

        val reset =
            assertIs<RaftSyncChangesFetch.Failed>(
                syncChangesFetchOf(
                    HomeNetworkResponse(
                        code = 0,
                        bodyText = null,
                        errorBodyText = "network_request_lifecycle_retired",
                        transportDiagnostics =
                            "engine=auth_refresh status=none kind=AUTH_REFRESH detail=refresh_after_401_failed " +
                                "refreshFailure=cancelled refreshContract=none",
                    )
                )
            )
        // A retired refresh after a 401 is still the server's 401: not `cancelled`.
        assertEquals("http_0", reset.code)
        assertEquals("cancelled", reset.transport?.kind)
    }

    @Test
    fun `a gate answer says it was not sent`() {
        val fetch =
            assertIs<RaftSyncChangesFetch.Failed>(
                syncChangesFetchOf(
                    HomeNetworkResponse(
                        code = 0,
                        bodyText = null,
                        transportDiagnostics = "engine=reachability_gate status=none kind=CONNECT gate=open retryInMs=800 epoch=0",
                    )
                )
            )
        assertEquals(SYNC_CHANGES_FAILURE_GATE_BLOCKED, fetch.transport?.notSentReason)
    }

    @Test
    fun `client side failure codes are exactly cancelled gate_blocked and auth_refresh_failed`() {
        assertTrue(isClientSideSyncChangesFailure(SYNC_CHANGES_FAILURE_CANCELLED))
        assertTrue(isClientSideSyncChangesFailure(SYNC_CHANGES_FAILURE_GATE_BLOCKED))
        assertTrue(isClientSideSyncChangesFailure(SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED))
        listOf("http_0", "timeout", "http_503", "preempted", "scope_retired").forEach { code ->
            kotlin.test.assertFalse(isClientSideSyncChangesFailure(code), code)
        }
    }
}
