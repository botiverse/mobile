package build.raft.app.data

import build.raft.app.RaftComputerPrivateNetworkGrantsController
import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ComputerPrivateNetworkGrantsTest {
    @Test
    fun parseComputerPrivateNetworkGrantsHandlesValidEmptyAndMalformedPayloads() {
        val body =
            """
            {
              "appliesToComputer": true,
              "grants": [
                {
                  "app": { "id": "app-1", "clientKey": "taskboard", "name": "Taskboard" },
                  "origin": "https://taskboard.example.ts.net",
                  "addressRanges": ["100.64.0.0/10", "fd7a:115c:a1e0::/48"],
                  "updatedAt": "2026-12-10T10:00:00.000Z",
                  "updatedBy": { "id": "u-1", "name": "Ada" }
                },
                {
                  "app": { "id": "app-2", "name": "Internal Wiki" },
                  "origin": "https://wiki.internal",
                  "addressRanges": ["10.0.0.0/8"],
                  "updatedAt": "2026-12-11T12:30:00.000Z",
                  "updatedBy": null
                }
              ]
            }
            """.trimIndent()

        val parsed = parseComputerPrivateNetworkGrants(body)
        assertEquals(
            ComputerPrivateNetworkGrants(
                grants =
                    listOf(
                        ComputerPrivateNetworkGrant(
                            appId = "app-1",
                            appName = "Taskboard",
                            origin = "https://taskboard.example.ts.net",
                            addressRanges = listOf("100.64.0.0/10", "fd7a:115c:a1e0::/48"),
                            updatedAt = "2026-12-10T10:00:00.000Z",
                            updatedBy = ComputerPrivateNetworkGrantAuthor(id = "u-1", name = "Ada"),
                        ),
                        ComputerPrivateNetworkGrant(
                            appId = "app-2",
                            appName = "Internal Wiki",
                            origin = "https://wiki.internal",
                            addressRanges = listOf("10.0.0.0/8"),
                            updatedAt = "2026-12-11T12:30:00.000Z",
                            updatedBy = null,
                        ),
                    ),
                appliesToComputer = true,
            ),
            parsed,
        )

        assertEquals(
            ComputerPrivateNetworkGrants(grants = emptyList(), appliesToComputer = false),
            parseComputerPrivateNetworkGrants("""{"appliesToComputer":false,"grants":[]}"""),
        )
        assertNull(parseComputerPrivateNetworkGrants(null))
        assertNull(parseComputerPrivateNetworkGrants(""))
        assertNull(parseComputerPrivateNetworkGrants("{}"))
        assertNull(parseComputerPrivateNetworkGrants("""{"grants":[]}"""))
        assertNull(parseComputerPrivateNetworkGrants("""{"appliesToComputer":"true","grants":[]}"""))
        assertNull(parseComputerPrivateNetworkGrants("""{"appliesToComputer":null,"grants":[]}"""))
        assertNull(parseComputerPrivateNetworkGrants("""{"appliesToComputer":true,"grants":"not-an-array"}"""))
        assertNull(parseComputerPrivateNetworkGrants("""{"appliesToComputer":true,"grants":[{"app":{"id":123,"name":"Taskboard"},"origin":"https://a","addressRanges":[],"updatedAt":"2026-12-10T00:00:00Z","updatedBy":null}]}"""))
        assertNull(parseComputerPrivateNetworkGrants("""{"appliesToComputer":true,"grants":[{"app":{"id":"a","name":"Taskboard"},"origin":"https://a","addressRanges":[42],"updatedAt":"2026-12-10T00:00:00Z","updatedBy":null}]}"""))
        assertNull(parseComputerPrivateNetworkGrants("""{"appliesToComputer":true,"grants":[{"app":{"id":"a","name":"Taskboard"},"origin":"https://a","addressRanges":[],"updatedAt":"2026-12-10T00:00:00Z","updatedBy":{"id":"u-1"}}]}"""))
        assertNull(parseComputerPrivateNetworkGrants("""{"appliesToComputer":true,"grants":[{"app":{"id":"a","name":"Taskboard"},"origin":"https://a","addressRanges":[],"updatedAt":"2026-12-10T00:00:00Z"}]}"""))
    }

    @Test
    fun networkRepositoryCallsIntegrationsPrivateNetworkGrantsWithMachineIdAndServerOverride() = runTest {
        val fake =
            FakeNetwork(
                ArrayDeque(
                    listOf(
                        HomeNetworkResponse(
                            200,
                            """{"appliesToComputer":false,"grants":[{"app":{"id":"app-1","name":"Taskboard"},"origin":"https://tb.ts.net","addressRanges":["100.64.0.0/10"],"updatedAt":"2026-12-10T10:00:00Z","updatedBy":{"id":"u-1","name":"Ada"}}]}""",
                        ),
                        HomeNetworkResponse(
                            code = 403,
                            bodyText = """{"code":"insufficient_role","error":"Only people who can see this Server's Computers can read this."}""",
                            responseHeaders = mapOf("X-Trace-Id" to listOf("0123456789abcdef0123456789abcdef")),
                        ),
                        HomeNetworkResponse(200, """{"grants":[]}"""),
                    )
                )
            )
        val repo = NetworkComputerPrivateNetworkGrantsRepository(fake)

        val content = assertIs<DataResult.Content<ComputerPrivateNetworkGrants>>(repo.listGrants(ServerId("srv-1"), "m-1")).data
        assertEquals(1, content.grants.size)
        assertEquals("app-1", content.grants.single().appId)
        assertFalse(content.appliesToComputer)

        val forbidden = assertIs<DataResult.Error>(repo.listGrants(ServerId("srv-1"), "m-1")).error
        assertEquals("insufficient_role", forbidden.serverCode)
        assertEquals("0123456789abcdef0123456789abcdef", forbidden.traceId)
        assertFalse(forbidden.retryable)

        val mismatch = assertIs<DataResult.Error>(repo.listGrants(ServerId("srv-2"), "m-2")).error
        assertEquals("private_network_grants_contract_mismatch", mismatch.code)

        val blankMachine = assertIs<DataResult.Error>(repo.listGrants(ServerId("srv-2"), "   ")).error
        assertEquals("private_network_grants_unavailable", blankMachine.code)

        assertEquals(
            listOf(
                Call("GET", "integrations/private-network-grants", listOf("machineId" to "m-1"), ServerId("srv-1")),
                Call("GET", "integrations/private-network-grants", listOf("machineId" to "m-1"), ServerId("srv-1")),
                Call("GET", "integrations/private-network-grants", listOf("machineId" to "m-2"), ServerId("srv-2")),
            ),
            fake.calls,
        )
    }

    @Test
    fun controllerRereadsOnOwnerChangeClearsStaleAppliesAndDropsOutOfOrderReads() = runTest {
        val firstGate = CompletableDeferred<DataResult<ComputerPrivateNetworkGrants>>()
        val secondGate = CompletableDeferred<DataResult<ComputerPrivateNetworkGrants>>()
        val thirdGate = CompletableDeferred<DataResult<ComputerPrivateNetworkGrants>>()
        val fourthGate = CompletableDeferred<DataResult<ComputerPrivateNetworkGrants>>()
        val fifthGate = CompletableDeferred<DataResult<ComputerPrivateNetworkGrants>>()
        val requested = mutableListOf<Pair<ServerId, String>>()
        val repo =
            object : ComputerPrivateNetworkGrantsRepository {
                override suspend fun listGrants(serverId: ServerId, machineId: String): DataResult<ComputerPrivateNetworkGrants> {
                    requested += serverId to machineId
                    return when (requested.size) {
                        1 -> firstGate.await()
                        2 -> secondGate.await()
                        3 -> thirdGate.await()
                        4 -> fourthGate.await()
                        5 -> fifthGate.await()
                        else -> DataResult.Error(ScreenError("private_network_grants_http_403", retryable = false))
                    }
                }
            }
        val controller = RaftComputerPrivateNetworkGrantsController(repo)

        // Raw daemon (enabled = false) never reads and stays empty.
        controller.refresh(ServerId("srv-1"), "m-daemon", ownerUserId = null, enabled = false)
        assertTrue(requested.isEmpty())
        assertEquals(ComputerPrivateNetworkGrants.Empty, controller.state)

        val grantA =
            ComputerPrivateNetworkGrant(
                appId = "app-a",
                appName = "Alpha",
                origin = "https://alpha.ts.net",
                addressRanges = listOf("100.64.0.0/10"),
                updatedAt = "2026-12-10T10:00:00Z",
                updatedBy = ComputerPrivateNetworkGrantAuthor("u-1", "Ada"),
            )
        val grantB =
            ComputerPrivateNetworkGrant(
                appId = "app-b",
                appName = "Beta",
                origin = "https://beta.ts.net",
                addressRanges = listOf("10.0.0.0/8"),
                updatedAt = "2026-12-11T10:00:00Z",
                updatedBy = null,
            )

        val job1 = launch { controller.refresh(ServerId("srv-1"), "m-1", ownerUserId = null, enabled = true) }
        runCurrent()
        val job2 = launch { controller.refresh(ServerId("srv-2"), "m-2", ownerUserId = "u-admin", enabled = true) }
        runCurrent()

        // Second request finishes first, then stale first response arrives and must be ignored.
        secondGate.complete(DataResult.Content(ComputerPrivateNetworkGrants(listOf(grantB), appliesToComputer = true)))
        job2.join()
        assertEquals(ComputerPrivateNetworkGrants(listOf(grantB), appliesToComputer = true), controller.state)

        firstGate.complete(DataResult.Content(ComputerPrivateNetworkGrants(listOf(grantA), appliesToComputer = false)))
        job1.join()
        assertEquals(ComputerPrivateNetworkGrants(listOf(grantB), appliesToComputer = true), controller.state)

        // Same-key refresh (e.g. pull-to-refresh after owner's server role changed) preserves state
        // while in flight, then updates appliesToComputer when the fresh answer arrives.
        val sameKeyJob = launch { controller.refresh(ServerId("srv-2"), "m-2", ownerUserId = "u-admin", enabled = true) }
        runCurrent()
        assertEquals(ComputerPrivateNetworkGrants(listOf(grantB), appliesToComputer = true), controller.state)
        thirdGate.complete(DataResult.Content(ComputerPrivateNetworkGrants(listOf(grantB), appliesToComputer = false)))
        sameKeyJob.join()
        assertEquals(ComputerPrivateNetworkGrants(listOf(grantB), appliesToComputer = false), controller.state)

        // Changing Owner to Public (null) clears previous state immediately and re-reads.
        val toPublicJob = launch { controller.refresh(ServerId("srv-2"), "m-2", ownerUserId = null, enabled = true) }
        runCurrent()
        assertEquals(ComputerPrivateNetworkGrants.Empty, controller.state)
        fourthGate.complete(DataResult.Content(ComputerPrivateNetworkGrants(listOf(grantB), appliesToComputer = false)))
        toPublicJob.join()
        assertEquals(ComputerPrivateNetworkGrants(listOf(grantB), appliesToComputer = false), controller.state)

        // Claiming Public -> admin Owner clears immediately and applies when server confirms.
        val claimJob = launch { controller.refresh(ServerId("srv-2"), "m-2", ownerUserId = "u-admin", enabled = true) }
        runCurrent()
        assertEquals(ComputerPrivateNetworkGrants.Empty, controller.state)
        fifthGate.complete(DataResult.Content(ComputerPrivateNetworkGrants(listOf(grantB), appliesToComputer = true)))
        claimJob.join()
        assertEquals(ComputerPrivateNetworkGrants(listOf(grantB), appliesToComputer = true), controller.state)

        // Switching to a third server whose read fails clears previous server grants cleanly.
        controller.refresh(ServerId("srv-3"), "m-3", ownerUserId = null, enabled = true)
        assertEquals(ComputerPrivateNetworkGrants.Empty, controller.state)
        assertEquals(
            listOf(
                ServerId("srv-1") to "m-1",
                ServerId("srv-2") to "m-2",
                ServerId("srv-2") to "m-2",
                ServerId("srv-2") to "m-2",
                ServerId("srv-2") to "m-2",
                ServerId("srv-3") to "m-3",
            ),
            requested,
        )
    }

    private data class Call(
        val method: String,
        val path: String,
        val query: List<Pair<String, String>>,
        val serverIdOverride: ServerId?,
    )

    private class FakeNetwork(
        private val responses: ArrayDeque<HomeNetworkResponse>,
    ) : RaftNetworkClient {
        val calls = mutableListOf<Call>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            calls += Call(method, path, query, serverIdOverride)
            return responses.removeFirst()
        }
    }
}
