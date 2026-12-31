@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.AgentMigrationComputer
import build.raft.app.AgentMigrationDurationUnit
import build.raft.app.AgentMigrationTargetReasonCopy
import build.raft.app.ComputerPlacementRefusalCopy
import build.raft.app.RaftComputerPlacementController
import build.raft.app.SharedCreateAgentMachineOption
import build.raft.app.agentMigrationResolvedTarget
import build.raft.app.agentMigrationTargetReasonText
import build.raft.app.computerPlacementAddableMembers
import build.raft.app.createAgentInitialMachineSelection
import build.raft.app.createAgentMachineChoiceOptions
import build.raft.app.createAgentMachineDropdownItems
import build.raft.app.formatPlacementRefusalText
import build.raft.app.members.AgentNotTakenCopy
import build.raft.app.members.formatAgentNotTakenEntryParts
import build.raft.app.members.membersAgentAwaitsComputer
import build.raft.app.members.membersServerRoleCanEditMachines
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import build.raft.app.recordComputerAllowedUsersFlagDecision
import build.raft.app.resolveComputerAllowedUsersFlag
import build.raft.app.shouldShowComputerPlacementSection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

@OptIn(ExperimentalCoroutinesApi::class)
class ComputerAllowedUsersTest {
    private class FakeFlagsApi(private val bodyByServer: Map<String, String>) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText = bodyByServer[serverId.value] ?: """{"evaluations":[]}""",
            )
    }

    private data class NetworkCall(
        val method: String,
        val path: String,
        val query: List<Pair<String, String>>,
        val serverIdOverride: ServerId?,
        val bodyText: String?,
    )

    private class FakeNetwork(
        private val responses: ArrayDeque<HomeNetworkResponse>,
    ) : RaftNetworkClient {
        val calls = mutableListOf<NetworkCall>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            calls += NetworkCall(method, path, query, serverIdOverride, bodyText)
            return responses.removeFirst()
        }
    }

    @Test
    fun featureFlagIsRegisteredDefaultOffAndHonorsDiagnosticOverrides() = runTest {
        assertTrue(COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)

        val flags =
            SharedServerFeatureFlags(
                FakeFlagsApi(
                    mapOf(
                        "srv-on" to """{"evaluations":[{"key":"computer_allowed_users_v0","enabled":true,"reason":"server_rule"}]}""",
                        "srv-off" to """{"evaluations":[{"key":"computer_allowed_users_v0","enabled":false,"reason":"default"}]}""",
                    )
                )
            )
        // Unresolved defaults OFF.
        assertFalse(flags.isComputerAllowedUsersEnabled(ServerId("srv-on")))
        assertFalse(flags.isComputerAllowedUsersEnabled(null))

        flags.prefetch(ServerId("srv-on"))
        flags.prefetch(ServerId("srv-off"))
        assertTrue(flags.isComputerAllowedUsersEnabled(ServerId("srv-on")))
        assertFalse(flags.isComputerAllowedUsersEnabled(ServerId("srv-off")))

        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { 1_000L },
                readStateController = ReadStateV1DiagnosticOverrideController { 1_000L },
            )
        val scope =
            DiagnosticFeatureFlagScope(
                environmentId = "https://raft.example",
                accountId = "u-1",
                serverId = "srv-off",
            )
        // Without entitlement, server state wins.
        assertFalse(resolveComputerAllowedUsersFlag(flags, registry, "srv-off"))
        assertTrue(resolveComputerAllowedUsersFlag(flags, registry, "srv-on"))

        registry.configureEntitlement(true)
        registry.observe(COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY, scope)
        registry.setMode(COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        recordComputerAllowedUsersFlagDecision(flags, registry, "https://raft.example", "u-1", "srv-off")
        assertTrue(resolveComputerAllowedUsersFlag(flags, registry, "srv-off"))

        registry.setMode(COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        assertFalse(resolveComputerAllowedUsersFlag(flags, registry, "srv-on"))

        registry.setMode(COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server)
        assertTrue(resolveComputerAllowedUsersFlag(flags, registry, "srv-on"))
        assertFalse(resolveComputerAllowedUsersFlag(flags, registry, "srv-off"))
    }

    @Test
    fun machinesListAndSyncedMachineRowsPropagateCanPlaceAgentsLive() = runTest {
        val network =
            FakeNetwork(
                ArrayDeque(
                    listOf(
                        HomeNetworkResponse(
                            code = 200,
                            bodyText =
                                """
                                {
                                  "machines": [
                                    {
                                      "id": "m-allowed",
                                      "name": "studio-mac",
                                      "status": "online",
                                      "computerVersion": "1.5.0",
                                      "runtimes": ["claude"]
                                    },
                                    {
                                      "id": "m-refused",
                                      "name": "lin-mac",
                                      "status": "online",
                                      "computerVersion": "1.5.0",
                                      "runtimes": ["claude"],
                                      "canPlaceAgents": false,
                                      "creator": { "id": "u-lin", "name": "lin", "displayName": "Lin" }
                                    }
                                  ]
                                }
                                """.trimIndent(),
                        ),
                        HomeNetworkResponse(
                            code = 200,
                            bodyText = """{"machines":[]}""",
                        ),
                    )
                )
            )
        val client = RaftComputersApiClient(RaftComputersNetworkApi(network))
        val loaded = assertIs<DataResult.Content<ComputerListSummary>>(client.machines(ServerId("srv-1"))).data.machines
        assertEquals(2, loaded.size)
        assertTrue(loaded[0].canPlaceAgents)
        assertFalse(loaded[1].canPlaceAgents)
        assertEquals("Lin", loaded[1].creator?.displayName)

        // Sync row updates canPlaceAgents both directions without keeping stale value from previous.
        val store = SharedComputersStore(computersApiClient = client, scope = backgroundScope)
        assertIs<DataResult.Content<SettingsComputersSnapshot>>(store.loadSettingsComputersForServer("srv-1", force = true))
        val initialRow =
            parseSyncedComputerRow(
                Json.parseToJsonElement(
                    """
                    {
                      "id": "m-refused",
                      "name": "lin-mac",
                      "status": "online",
                      "computerVersion": "1.5.0",
                      "canPlaceAgents": false,
                      "creator": { "id": "u-lin", "name": "lin", "displayName": "Lin" }
                    }
                    """.trimIndent()
                ).jsonObject
            )
        assertNotNull(initialRow)
        assertFalse(initialRow.canPlaceAgents)
        store.applySyncedMachineRows("srv-1", listOf(initialRow), emptySet())

        val pickerAfterFalse = store.computerPickerSliceFlow("srv-1").first().machines
        assertEquals(false, pickerAfterFalse.single().canPlaceAgents)
        assertEquals("Lin", pickerAfterFalse.single().creatorName)
        assertEquals(false, store.migrationComputersFlow("srv-1").first().single().canPlaceAgents)

        // Placement later allows this viewer (field omitted on server means true).
        val allowedAgainRow =
            parseSyncedComputerRow(
                Json.parseToJsonElement(
                    """
                    {
                      "id": "m-refused",
                      "name": "lin-mac",
                      "status": "online",
                      "computerVersion": "1.5.0"
                    }
                    """.trimIndent()
                ).jsonObject
            )
        assertNotNull(allowedAgainRow)
        assertTrue(allowedAgainRow.canPlaceAgents)
        store.applySyncedMachineRows("srv-1", listOf(allowedAgainRow), emptySet())

        val pickerAfterTrue = store.computerPickerSliceFlow("srv-1").first().machines
        assertEquals(true, pickerAfterTrue.single().canPlaceAgents)
        assertEquals(true, store.migrationComputersFlow("srv-1").first().single().canPlaceAgents)
    }

    @Test
    fun parseComputerPlacementAndAgentNotTakenByHandleValidAndMalformedPayloads() {
        assertEquals("""{"mode":"everyone"}""", buildComputerPlacementModeBody(ComputerPlacementMode.Everyone))
        assertEquals("""{"mode":"list"}""", buildComputerPlacementModeBody(ComputerPlacementMode.List))

        val validBody =
            """
            {
              "mode": "list",
              "attachedBy": { "userId": "u-lin", "name": "lin" },
              "users": [
                {
                  "userId": "u-sam",
                  "name": "sam",
                  "addedBy": { "userId": "u-lin", "name": "lin" },
                  "addedAt": "2026-12-20T10:00:00.000Z"
                },
                {
                  "userId": "u-kai",
                  "name": "kai",
                  "addedBy": null,
                  "addedAt": "2026-12-21T11:00:00.000Z"
                }
              ],
              "notTaken": [
                {
                  "agentId": "a-1",
                  "name": "Atlas",
                  "reason": "creator_not_allowed",
                  "creator": { "userId": "u-pat", "name": "pat" }
                },
                {
                  "agentId": "a-2",
                  "name": "LegacyBot",
                  "reason": "no_creator",
                  "creator": null
                }
              ],
              "canEdit": true,
              "canPlace": true
            }
            """.trimIndent()
        val parsed = parseComputerPlacement(validBody)
        assertEquals(
            ComputerPlacement(
                mode = ComputerPlacementMode.List,
                attachedBy = ComputerPlacementPerson("u-lin", "lin"),
                users =
                    listOf(
                        ComputerPlacementUser(
                            userId = "u-sam",
                            name = "sam",
                            addedBy = ComputerPlacementPerson("u-lin", "lin"),
                            addedAt = "2026-12-20T10:00:00.000Z",
                        ),
                        ComputerPlacementUser(
                            userId = "u-kai",
                            name = "kai",
                            addedBy = null,
                            addedAt = "2026-12-21T11:00:00.000Z",
                        ),
                    ),
                notTaken =
                    listOf(
                        ComputerPlacementNotTakenAgent(
                            agentId = "a-1",
                            name = "Atlas",
                            reason = ComputerNotTakenReason.CreatorNotAllowed,
                            creator = ComputerPlacementPerson("u-pat", "pat"),
                        ),
                        ComputerPlacementNotTakenAgent(
                            agentId = "a-2",
                            name = "LegacyBot",
                            reason = ComputerNotTakenReason.NoCreator,
                            creator = null,
                        ),
                    ),
                canEdit = true,
                canPlace = true,
            ),
            parsed,
        )

        // Null attachedBy is valid.
        val nullAttached =
            parseComputerPlacement(
                """{"mode":"everyone","attachedBy":null,"users":[],"notTaken":[],"canEdit":false,"canPlace":true}"""
            )
        assertNotNull(nullAttached)
        assertNull(nullAttached.attachedBy)
        assertFalse(nullAttached.canEdit)

        // Malformed / contract-mismatched payloads fail closed to null.
        assertNull(parseComputerPlacement(null))
        assertNull(parseComputerPlacement(""))
        assertNull(parseComputerPlacement("{}"))
        assertNull(parseComputerPlacement("""{"mode":"unknown","attachedBy":null,"users":[],"notTaken":[],"canEdit":true,"canPlace":true}"""))
        assertNull(parseComputerPlacement("""{"mode":"list","users":[],"notTaken":[],"canEdit":true,"canPlace":true}"""))
        assertNull(parseComputerPlacement("""{"mode":"list","attachedBy":null,"users":[],"notTaken":[],"canEdit":"true","canPlace":true}"""))

        // notTakenBy parsing skips unknown future reasons without dropping valid items.
        val detailBody =
            """
            {
              "id": "a-1",
              "name": "Atlas",
              "notTakenBy": [
                {
                  "machineId": "m-1",
                  "machineName": "lin-mac",
                  "reason": "creator_not_allowed",
                  "creator": { "userId": "u-pat", "name": "pat" },
                  "ask": { "userId": "u-lin", "name": "lin" }
                },
                {
                  "machineId": "m-future",
                  "machineName": "future-mac",
                  "reason": "some_future_reason",
                  "creator": null,
                  "ask": null
                },
                {
                  "machineId": "m-2",
                  "machineName": "shared-box",
                  "reason": "no_creator",
                  "creator": null,
                  "ask": null
                }
              ]
            }
            """.trimIndent()
        assertEquals(
            listOf(
                AgentNotTakenBy(
                    machineId = "m-1",
                    machineName = "lin-mac",
                    reason = ComputerNotTakenReason.CreatorNotAllowed,
                    creator = ComputerPlacementPerson("u-pat", "pat"),
                    ask = ComputerPlacementPerson("u-lin", "lin"),
                ),
                AgentNotTakenBy(
                    machineId = "m-2",
                    machineName = "shared-box",
                    reason = ComputerNotTakenReason.NoCreator,
                    creator = null,
                    ask = null,
                ),
            ),
            parseAgentNotTakenByFromDetailBody(detailBody),
        )
    }

    @Test
    fun networkComputerPlacementRepositorySendsExpectedRequestsAndPreservesErrors() = runTest {
        val okJson = """{"mode":"list","attachedBy":{"userId":"u-lin","name":"lin"},"users":[],"notTaken":[],"canEdit":true,"canPlace":true}"""
        val network =
            FakeNetwork(
                ArrayDeque(
                    listOf(
                        HomeNetworkResponse(200, okJson),
                        HomeNetworkResponse(200, okJson),
                        HomeNetworkResponse(200, okJson),
                        HomeNetworkResponse(200, okJson),
                        HomeNetworkResponse(
                            code = 403,
                            bodyText = """{"code":"computer_placement_forbidden","error":"Only Lin or a server owner or admin can change this."}""",
                            responseHeaders = mapOf("X-Trace-Id" to listOf("0123456789abcdef0123456789abcdef")),
                        ),
                    )
                )
            )
        val repo = NetworkComputerPlacementRepository(network)
        assertIs<DataResult.Content<ComputerPlacement>>(repo.getPlacement(ServerId("srv-1"), "m-1"))
        assertIs<DataResult.Content<ComputerPlacement>>(repo.setMode(ServerId("srv-1"), "m-1", ComputerPlacementMode.List))
        assertIs<DataResult.Content<ComputerPlacement>>(repo.addUser(ServerId("srv-1"), "m-1", "u-sam"))
        assertIs<DataResult.Content<ComputerPlacement>>(repo.removeUser(ServerId("srv-1"), "m-1", "u-sam"))
        val forbidden = assertIs<DataResult.Error>(repo.setMode(ServerId("srv-1"), "m-1", ComputerPlacementMode.Everyone)).error
        assertEquals(403, forbidden.httpStatus)
        assertEquals("computer_placement_forbidden", forbidden.serverCode)
        assertEquals("Only Lin or a server owner or admin can change this.", forbidden.serverMessage)
        assertEquals("0123456789abcdef0123456789abcdef", forbidden.traceId)
        assertFalse(forbidden.retryable)

        assertEquals(
            listOf(
                NetworkCall("GET", "servers/srv-1/machines/m-1/placement", emptyList(), ServerId("srv-1"), null),
                NetworkCall("PUT", "servers/srv-1/machines/m-1/placement", emptyList(), ServerId("srv-1"), """{"mode":"list"}"""),
                NetworkCall("PUT", "servers/srv-1/machines/m-1/placement/users/u-sam", emptyList(), ServerId("srv-1"), null),
                NetworkCall("DELETE", "servers/srv-1/machines/m-1/placement/users/u-sam", emptyList(), ServerId("srv-1"), null),
                NetworkCall("PUT", "servers/srv-1/machines/m-1/placement", emptyList(), ServerId("srv-1"), """{"mode":"everyone"}"""),
            ),
            network.calls,
        )
    }

    @Test
    fun agentsApiParsesNotTakenByAndPreservesComputerNotAllowed403Message() = runTest {
        val network =
            FakeNetwork(
                ArrayDeque(
                    listOf(
                        HomeNetworkResponse(
                            code = 200,
                            bodyText =
                                """
                                {
                                  "id": "a-1",
                                  "name": "atlas",
                                  "displayName": "Atlas",
                                  "runtime": "claude",
                                  "status": "stopped",
                                  "notTakenBy": [
                                    {
                                      "machineId": "m-1",
                                      "machineName": "lin-mac",
                                      "reason": "creator_not_allowed",
                                      "creator": { "userId": "u-pat", "name": "pat" },
                                      "ask": { "userId": "u-lin", "name": "lin" }
                                    }
                                  ]
                                }
                                """.trimIndent(),
                        ),
                        HomeNetworkResponse(
                            code = 403,
                            bodyText =
                                """{"code":"computer_not_allowed","error":"This Computer only takes agents from people on its list."}""",
                        ),
                    )
                )
            )
        val client = RaftAgentsApiClient(RaftAgentsNetworkApi(network))
        val summary = assertIs<DataResult.Content<AgentSummary>>(client.agent(MemberId("a-1"))).data
        assertEquals(1, summary.notTakenBy.size)
        assertEquals("m-1", summary.notTakenBy.single().machineId)
        assertEquals("lin-mac", summary.notTakenBy.single().machineName)
        assertEquals(summary.notTakenBy, summary.toAgentDetailSummary().notTakenBy)

        val refused =
            assertIs<DataResult.Error>(
                client.createAgent("""{"name":"atlas","machineId":"m-1","runtime":"claude"}""")
            ).error
        assertEquals("computer_not_allowed", refused.code)
        assertEquals("computer_not_allowed", refused.serverCode)
        assertEquals(403, refused.httpStatus)
        assertEquals("This Computer only takes agents from people on its list.", refused.serverMessage)
        assertEquals(
            "This Computer only takes agents from people on its list.",
            createAgentFallbackErrorText(refused, "Could not create agent"),
        )
    }

    @Test
    fun migrationErrorCopyEligibilityParsingAndReasonTextHandleTargetComputerNotAllowed() {
        val presented =
            migrationErrorPresentation(
                MigrationErrorInput(
                    code = AgentMigrationErrorCodes.TargetComputerNotAllowed,
                    context = MigrationErrorContext.Start,
                )
            )
        assertEquals(listOf(MigrationText(MigrationCopy.ErrorTargetNotAllowed)), presented.messageParts)
        assertEquals(AgentMigrationErrorCodes.TargetComputerNotAllowed, presented.technicalCode)

        val parsed =
            parseSharedAgentMigrationTargets(
                """
                {
                  "targets": [
                    {
                      "machineId": "m-self",
                      "eligibility": {
                        "ok": false,
                        "reasons": [{ "code": "TARGET_COMPUTER_NOT_ALLOWED", "blocking": true, "owner": { "kind": "self" } }]
                      }
                    },
                    {
                      "machineId": "m-owner",
                      "eligibility": {
                        "ok": false,
                        "reasons": [{ "code": "TARGET_COMPUTER_NOT_ALLOWED", "blocking": true, "owner": { "kind": "machineOwner", "userId": "u-lin", "name": "Lin" } }]
                      }
                    },
                    {
                      "machineId": "m-admin",
                      "eligibility": {
                        "ok": false,
                        "reasons": [{ "code": "TARGET_COMPUTER_NOT_ALLOWED", "blocking": true, "owner": { "kind": "admin", "userId": "u-adm", "name": "Ada" } }]
                      }
                    },
                    {
                      "machineId": "m-unnamed",
                      "eligibility": {
                        "ok": false,
                        "reasons": [{ "code": "TARGET_COMPUTER_NOT_ALLOWED", "blocking": true, "owner": { "kind": "admin", "userId": "u-adm", "name": "" } }]
                      }
                    }
                  ]
                }
                """.trimIndent()
            )
        assertNotNull(parsed)
        val reasonCopy = sampleMigrationReasonCopy()

        assertEquals(
            "Only people on its list · you can add yourself",
            agentMigrationTargetReasonText(
                reason = parsed.getValue("m-self").reasons.single(),
                runtimeName = "Claude Code",
                lastHeartbeat = null,
                offlineObservedAtMs = null,
                nowMillis = 0L,
                copy = reasonCopy,
            ),
        )
        assertEquals(
            "Only people on its list · Lin can add you",
            agentMigrationTargetReasonText(
                reason = parsed.getValue("m-owner").reasons.single(),
                runtimeName = "Claude Code",
                lastHeartbeat = null,
                offlineObservedAtMs = null,
                nowMillis = 0L,
                copy = reasonCopy,
            ),
        )
        assertEquals(
            "Only people on its list · Ada can add you",
            agentMigrationTargetReasonText(
                reason = parsed.getValue("m-admin").reasons.single(),
                runtimeName = "Claude Code",
                lastHeartbeat = null,
                offlineObservedAtMs = null,
                nowMillis = 0L,
                copy = reasonCopy,
            ),
        )
        assertEquals(
            "Only people on its list · an owner or admin can add you",
            agentMigrationTargetReasonText(
                reason = parsed.getValue("m-unnamed").reasons.single(),
                runtimeName = "Claude Code",
                lastHeartbeat = null,
                offlineObservedAtMs = null,
                nowMillis = 0L,
                copy = reasonCopy,
            ),
        )

        // Move target auto-selection skips Computers with canPlaceAgents == false.
        val targets =
            listOf(
                AgentMigrationComputer(id = "m-refused", name = "Refused", online = true, isComputer = true, canPlaceAgents = false),
                AgentMigrationComputer(id = "m-ok", name = "Allowed", online = true, isComputer = true, canPlaceAgents = true),
            )
        assertEquals("m-ok", agentMigrationResolvedTarget(choice = "m-refused", targets = targets, hostedAvailable = false))
        assertEquals(null, agentMigrationResolvedTarget(choice = null, targets = listOf(targets[0]), hostedAvailable = false))
    }

    @Test
    fun createAgentPickerNeverPreselectsRefusedAndGroupsUnderCantCreateHere() {
        val refusalCopy =
            ComputerPlacementRefusalCopy(
                withActor = { step, actor -> "$step · $actor" },
                refusesYou = "Only people on its list",
                canAddYouSelf = "you can add yourself",
                canAddYouOther = { "$it can add you" },
                adminCanAddYou = "an owner or admin can add you",
            )
        assertEquals("Only people on its list · you can add yourself", formatPlacementRefusalText(true, "Lin", refusalCopy))
        assertEquals("Only people on its list · Lin can add you", formatPlacementRefusalText(false, "Lin", refusalCopy))
        assertEquals("Only people on its list · an owner or admin can add you", formatPlacementRefusalText(false, null, refusalCopy))

        val refusedMine =
            SharedCreateAgentMachineOption(
                id = "m-refused",
                name = "lin-mac",
                status = "online",
                mine = true,
                description = "Owner note",
                canPlaceAgents = false,
                creatorName = "Lin",
            )
        val allowedOther =
            SharedCreateAgentMachineOption(
                id = "m-open",
                name = "lab-mac",
                status = "online",
                mine = false,
                description = "Shared box",
                canPlaceAgents = true,
            )
        // Refused Computer is never preselected even when it is mine, initial, suggested, or required.
        assertEquals(
            "m-open",
            createAgentInitialMachineSelection(
                machines = listOf(refusedMine, allowedOther),
                requiredComputer = null,
                suggestedComputer = "m-refused",
                initialComputer = "m-refused",
            ),
        )
        assertNull(
            createAgentInitialMachineSelection(
                machines = listOf(refusedMine, allowedOther),
                requiredComputer = "m-refused",
                suggestedComputer = null,
                initialComputer = null,
            ),
        )

        val dropdownItems =
            createAgentMachineDropdownItems(
                machines = listOf(refusedMine, allowedOther),
                requiredComputer = null,
                refusalOf = { machine ->
                    if (machine.canPlaceAgents) null else formatPlacementRefusalText(false, machine.creatorName, refusalCopy)
                },
            )
        assertFalse(dropdownItems[0].enabled)
        assertTrue(dropdownItems[0].refused)
        assertEquals("Only people on its list · Lin can add you", dropdownItems[0].description)
        assertTrue(dropdownItems[1].enabled)
        assertFalse(dropdownItems[1].refused)

        val options =
            createAgentMachineChoiceOptions(
                items = dropdownItems,
                quotaLines = mapOf("m-refused" to "Quota hidden", "m-open" to "90% left"),
                cantCreateHereGroup = "Can't create here",
            )
        // Allowed option comes first without group; refused option comes last in Can't create here without quota.
        assertEquals(listOf("m-open", "m-refused"), options.map { it.value })
        assertNull(options[0].group)
        assertEquals("Shared box\n90% left", options[0].description)
        assertTrue(options[0].enabled)
        assertEquals("Can't create here", options[1].group)
        assertEquals("Only people on its list · Lin can add you", options[1].description)
        assertFalse(options[1].enabled)
        assertEquals("create-agent-refused-computer-m-refused", options[1].testTag)
    }

    @Test
    fun agentNotTakenGatingAndCopyCoverAllCreatorAndViewerCombinations() {
        assertTrue(
            membersAgentAwaitsComputer(
                machineId = null,
                deleted = false,
                isExternalAgent = false,
                runtime = "claude",
                managedByApp = false,
                isBoundedPublicProjection = false,
            )
        )
        assertFalse(
            membersAgentAwaitsComputer(
                machineId = "m-1",
                deleted = false,
                isExternalAgent = false,
                runtime = "claude",
                managedByApp = false,
                isBoundedPublicProjection = false,
            )
        )
        assertFalse(
            membersAgentAwaitsComputer(
                machineId = null,
                deleted = true,
                isExternalAgent = false,
                runtime = "claude",
                managedByApp = false,
                isBoundedPublicProjection = false,
            )
        )
        assertFalse(
            membersAgentAwaitsComputer(
                machineId = null,
                deleted = false,
                isExternalAgent = true,
                runtime = "claude",
                managedByApp = false,
                isBoundedPublicProjection = false,
            )
        )
        assertFalse(
            membersAgentAwaitsComputer(
                machineId = null,
                deleted = false,
                isExternalAgent = false,
                runtime = "claude",
                managedByApp = true,
                isBoundedPublicProjection = false,
            )
        )
        assertFalse(
            membersAgentAwaitsComputer(
                machineId = null,
                deleted = false,
                isExternalAgent = false,
                runtime = "claude",
                managedByApp = false,
                isBoundedPublicProjection = true,
            )
        )
        assertTrue(membersServerRoleCanEditMachines("owner"))
        assertTrue(membersServerRoleCanEditMachines("admin"))
        assertFalse(membersServerRoleCanEditMachines("member"))
        assertFalse(membersServerRoleCanEditMachines("guest"))
        assertFalse(membersServerRoleCanEditMachines(null))

        val copy =
            AgentNotTakenCopy(
                creator = { c, p -> "$c didn't take this agent because $p isn't on its list." },
                creatorYou = { c -> "$c didn't take this agent because you aren't on its list." },
                creatorUnknown = { c -> "$c didn't take this agent because its creator isn't on its list." },
                noCreator = { c -> "$c didn't take this agent because only people on its list can put agents there." },
                youCanAddSelf = "You can add yourself to the list.",
                youCanAddOther = { p -> "You can add $p to the list." },
                askToAddSelf = { a -> "Ask $a to add you." },
                askToAddOther = { a, p -> "Ask $a to add $p." },
                askAdminToAddSelf = "Ask a server owner or admin to add you.",
                askAdminToAddOther = { p -> "Ask a server owner or admin to add $p." },
                youCanMove = "You can move it there.",
                askToMove = { a -> "Ask $a to move it there." },
                askAdminToMove = "Ask a server owner or admin to move it there.",
            )
        val entry =
            AgentNotTakenBy(
                machineId = "m-1",
                machineName = "lin-mac",
                reason = ComputerNotTakenReason.CreatorNotAllowed,
                creator = ComputerPlacementPerson("u-pat", "pat"),
                ask = ComputerPlacementPerson("u-lin", "lin"),
            )
        // Creator is viewer, ordinary member -> ask attacher.
        assertEquals(
            "lin-mac didn't take this agent because you aren't on its list." to "Ask Lin to add you.",
            formatAgentNotTakenEntryParts(
                entry = entry,
                computerPlaceholder = "lin-mac",
                currentUserId = "u-pat",
                canEditMachines = false,
                resolveName = { if (it.userId == "u-lin") "Lin" else "Pat" },
                copy = copy,
            ),
        )
        // Viewer is attacher -> you can add Pat.
        assertEquals(
            "lin-mac didn't take this agent because Pat isn't on its list." to "You can add Pat to the list.",
            formatAgentNotTakenEntryParts(
                entry = entry,
                computerPlaceholder = "lin-mac",
                currentUserId = "u-lin",
                canEditMachines = false,
                resolveName = { if (it.userId == "u-lin") "Lin" else "Pat" },
                copy = copy,
            ),
        )
        // No creator, viewer is admin while Computer has an attacher -> ask attacher to move (admin may not be on list).
        val noCreatorEntry =
            AgentNotTakenBy(
                machineId = "m-1",
                machineName = "lin-mac",
                reason = ComputerNotTakenReason.NoCreator,
                creator = null,
                ask = ComputerPlacementPerson("u-lin", "lin"),
            )
        assertEquals(
            "lin-mac didn't take this agent because only people on its list can put agents there." to "Ask Lin to move it there.",
            formatAgentNotTakenEntryParts(
                entry = noCreatorEntry,
                computerPlaceholder = "lin-mac",
                currentUserId = "u-admin",
                canEditMachines = true,
                resolveName = { "Lin" },
                copy = copy,
            ),
        )
        // No creator, no attacher, viewer is admin -> you can move.
        assertEquals(
            "shared-box didn't take this agent because only people on its list can put agents there." to "You can move it there.",
            formatAgentNotTakenEntryParts(
                entry = noCreatorEntry.copy(machineName = "shared-box", ask = null),
                computerPlaceholder = "shared-box",
                currentUserId = "u-admin",
                canEditMachines = true,
                resolveName = { it.name },
                copy = copy,
            ),
        )
    }

    @Test
    fun placementControllerHandlesFlagOffErrorsOptimisticRollbackAndStaleReads() = runTest {
        val gate1 = CompletableDeferred<DataResult<ComputerPlacement>>()
        val gate2 = CompletableDeferred<DataResult<ComputerPlacement>>()
        var getCalls = 0
        var modeResult: DataResult<ComputerPlacement> =
            DataResult.Error(ScreenError("computer_placement_forbidden", httpStatus = 403, serverMessage = "Server says no"))

        val listPlacement =
            ComputerPlacement(
                mode = ComputerPlacementMode.List,
                attachedBy = ComputerPlacementPerson("u-lin", "lin"),
                users = listOf(ComputerPlacementUser("u-sam", "sam", ComputerPlacementPerson("u-lin", "lin"), "2026-12-20T00:00:00Z")),
                notTaken = emptyList(),
                canEdit = true,
                canPlace = true,
            )
        val everyonePlacement = listPlacement.copy(mode = ComputerPlacementMode.Everyone, users = emptyList())

        val repo =
            object : ComputerPlacementRepository {
                override suspend fun getPlacement(serverId: ServerId, machineId: String): DataResult<ComputerPlacement> {
                    getCalls += 1
                    return when (getCalls) {
                        1 -> gate1.await()
                        2 -> gate2.await()
                        3 -> DataResult.Content(listPlacement)
                        4 -> DataResult.Error(ScreenError("server_error", httpStatus = 500, retryable = true))
                        else -> DataResult.Error(ScreenError("feature_disabled", httpStatus = 404, retryable = false))
                    }
                }

                override suspend fun setMode(serverId: ServerId, machineId: String, mode: ComputerPlacementMode) = modeResult
                override suspend fun addUser(serverId: ServerId, machineId: String, userId: String) = DataResult.Content(listPlacement)
                override suspend fun removeUser(serverId: ServerId, machineId: String, userId: String) = DataResult.Content(everyonePlacement)
            }
        val controller = RaftComputerPlacementController(repo)

        // Flag off -> zero network requests, section hidden.
        controller.refresh(ServerId("srv-1"), "m-1", enabled = false)
        assertEquals(0, getCalls)
        assertFalse(shouldShowComputerPlacementSection(enabled = false, isComputer = true, placement = listPlacement))

        // Out-of-order reads: second finishes first, stale first is dropped.
        val j1 = launch { controller.refresh(ServerId("srv-1"), "m-1", enabled = true) }
        runCurrent()
        val j2 = launch { controller.refresh(ServerId("srv-1"), "m-1", enabled = true) }
        runCurrent()
        gate2.complete(DataResult.Content(listPlacement))
        j2.join()
        assertEquals(ComputerPlacementMode.List, controller.placement?.mode)
        gate1.complete(DataResult.Content(everyonePlacement))
        j1.join()
        assertEquals(ComputerPlacementMode.List, controller.placement?.mode)

        // Failed mode write surfaces server message, clears choosingMode, and re-reads current truth.
        controller.setMode(ServerId("srv-1"), "m-1", ComputerPlacementMode.Everyone, fallbackError = "Fallback error")
        assertNull(controller.choosingMode)
        assertEquals("Server says no", controller.modeError)
        assertEquals(ComputerPlacementMode.List, controller.placement?.mode)

        // 5xx read preserves previous placement; 4xx read clears it.
        controller.refresh(ServerId("srv-1"), "m-1", enabled = true)
        assertEquals(listPlacement, controller.placement)
        controller.refresh(ServerId("srv-1"), "m-1", enabled = true)
        assertNull(controller.placement)

        // Addable members filter excludes agents, guests, inactive users, attacher, and existing users.
        val members =
            listOf(
                MemberProfile(MemberId("u-lin"), "Lin", "lin", MemberKind.Human, serverRole = "member"),
                MemberProfile(MemberId("u-sam"), "Sam", "sam", MemberKind.Human, serverRole = "member"),
                MemberProfile(MemberId("u-guest"), "Guest", "guest", MemberKind.Human, serverRole = "guest"),
                MemberProfile(MemberId("u-inactive"), "Old", "old", MemberKind.Human, serverRole = "member", membershipStatus = "removed"),
                MemberProfile(MemberId("a-1"), "Atlas", "atlas", MemberKind.Agent),
                MemberProfile(MemberId("u-ada"), "Ada", "ada", MemberKind.Human, serverRole = "admin"),
            )
        assertEquals(listOf(MemberId("u-ada")), computerPlacementAddableMembers(listPlacement, members).map { it.id })
    }

    @Test
    fun notAutomaticReasonMemberOwnReadOnlyPlacementAndHiddenComputerAwaitsBehavior() {
        // 1. `not_automatic` parses cleanly in both placement `notTaken` and agent `notTakenBy` (slock #20326).
        val placement =
            assertNotNull(
                parseComputerPlacement(
                    """
                    {
                      "mode": "list",
                      "attachedBy": { "userId": "u-lin", "name": "lin" },
                      "users": [],
                      "notTaken": [
                        { "agentId": "a-1", "name": "atlas", "reason": "not_automatic", "creator": { "userId": "u-lin", "name": "lin" } }
                      ],
                      "canEdit": false,
                      "canPlace": true
                    }
                    """.trimIndent(),
                ),
            )
        assertEquals(ComputerNotTakenReason.NotAutomatic, placement.notTaken.single().reason)

        val notTakenBy =
            parseAgentNotTakenByFromDetailBody(
                """
                {
                  "notTakenBy": [
                    {
                      "machineId": "m-1",
                      "machineName": "lin-mac",
                      "reason": "not_automatic",
                      "creator": { "userId": "u-lin", "name": "lin" },
                      "ask": { "userId": "u-lin", "name": "lin" }
                    }
                  ]
                }
                """.trimIndent(),
            )
        assertEquals(1, notTakenBy.size)
        assertEquals(ComputerNotTakenReason.NotAutomatic, notTakenBy.single().reason)

        // 2. `formatAgentNotTakenEntryParts` renders `not_automatic` with optional "you can move" suffix.
        val copy =
            build.raft.app.members.AgentNotTakenCopy(
                creator = { c, p -> "$c creator $p" },
                creatorYou = { c -> "$c you" },
                creatorUnknown = { c -> "$c unknown" },
                noCreator = { c -> "$c none" },
                notAutomatic = { c -> "$c doesn't take agents by itself." },
                youCanAddSelf = "add self",
                youCanAddOther = { "add $it" },
                askToAddSelf = { "ask $it self" },
                askToAddOther = { a, p -> "ask $a for $p" },
                askAdminToAddSelf = "ask admin self",
                askAdminToAddOther = { "ask admin for $it" },
                youCanMove = "You can move it there from its profile.",
                askToMove = { "ask $it move" },
                askAdminToMove = "ask admin move",
            )
        val (whyCanMove, nextCanMove) =
            build.raft.app.members.formatAgentNotTakenEntryParts(
                entry = notTakenBy.single(),
                computerPlaceholder = "lin-mac",
                currentUserId = "u-other",
                canEditMachines = false,
                resolveName = { it.name },
                copy = copy,
                canMoveNotAutomatic = true,
            )
        assertEquals("lin-mac doesn't take agents by itself.", whyCanMove)
        assertEquals("You can move it there from its profile.", nextCanMove)

        // Even when the viewer is `ask` (attacher) or an admin, `canMoveNotAutomatic = false`
        // (e.g. cannot view private agent surfaces or machine is not placeable) hides the move line.
        val (_, nextCannotMove) =
            build.raft.app.members.formatAgentNotTakenEntryParts(
                entry = notTakenBy.single(),
                computerPlaceholder = "lin-mac",
                currentUserId = "u-lin",
                canEditMachines = true,
                resolveName = { it.name },
                copy = copy,
                canMoveNotAutomatic = false,
            )
        assertEquals("", nextCannotMove)

        // 5. `agentMigrateCardPlacesWithoutSource` treats `computerHidden = true` as on a Computer
        //    (so it is a Pro migration unless `computer_access_revoked`, never placed without source).
        assertFalse(
            build.raft.app.thread.agentMigrateCardPlacesWithoutSource(
                executionMode = "byoc",
                machineId = null,
                blockedReason = null,
                computerHidden = true,
            ),
        )
        assertTrue(
            build.raft.app.thread.agentMigrateCardPlacesWithoutSource(
                executionMode = "byoc",
                machineId = null,
                blockedReason = "computer_access_revoked",
                computerHidden = true,
            ),
        )

        // 3. `shouldShowComputerPlacementSection` hides a revoked, empty member's Computer read-only
        //    and keeps a populated member's Computer visible read-only for owners/admins.
        val emptyRevoked =
            ComputerPlacement(
                mode = ComputerPlacementMode.List,
                attachedBy = null,
                users = emptyList(),
                notTaken = emptyList(),
                canEdit = false,
                canPlace = false,
            )
        assertFalse(shouldShowComputerPlacementSection(enabled = true, isComputer = true, placement = emptyRevoked, membersOwn = true))
        assertTrue(shouldShowComputerPlacementSection(enabled = true, isComputer = true, placement = placement, membersOwn = true))

        // 4. `membersAgentAwaitsComputer` treats `computerHidden = true` as on a Computer (not awaiting one).
        assertFalse(
            build.raft.app.members.membersAgentAwaitsComputer(
                machineId = null,
                deleted = false,
                isExternalAgent = false,
                runtime = "claude",
                managedByApp = false,
                isBoundedPublicProjection = false,
                computerHidden = true,
            ),
        )
    }

    private fun sampleMigrationReasonCopy(): AgentMigrationTargetReasonCopy =
        AgentMigrationTargetReasonCopy(
            offline = "Offline",
            offlineSince = { "Offline $it" },
            withActor = { r, a -> "$r · $a" },
            computerTooOld = "Update required",
            runtimeMissing = { "$it not installed" },
            runtimeDetecting = { "Checking $it" },
            diskFull = "Disk full",
            signedOut = { "$it signed out" },
            rejected = { "$it sign-in rejected" },
            usageLimit = { "$it at limit" },
            backIn = { "back in $it" },
            needsAction = "Needs action",
            canUpdateSelf = "you can update it",
            canUpdateOther = { "$it can update it" },
            canInstallSelf = "you can install it",
            canInstallOther = { "$it can install it" },
            canSignInSelf = "you can sign in",
            canSignInOther = { "$it can sign in" },
            canSignInAgainSelf = "you can sign in again",
            canSignInAgainOther = { "$it can sign in again" },
            canFixSelf = "you can fix it",
            canFixOther = { "$it can fix it" },
            formatDuration = { unit, count ->
                when (unit) {
                    AgentMigrationDurationUnit.Minutes -> "${count}m"
                    AgentMigrationDurationUnit.Hours -> "${count}h"
                    AgentMigrationDurationUnit.Days -> "${count}d"
                }
            },
        )
}
