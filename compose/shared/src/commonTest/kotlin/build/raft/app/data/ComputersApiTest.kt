package build.raft.app.data

import build.raft.app.ResolvedRuntimeRaftCapabilities
import build.raft.app.RuntimeCapabilitySource
import build.raft.app.runPortableCoroutineTest
import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ComputersApiTest {
    @Test
    fun typedComputersApiAcceptsCanonicalUpstreamShapes() = runPortableCoroutineTest {
        val transport = RecordingComputersApi()
        val client = RaftComputersApiClient(transport)
        val serverId = ServerId("server-1")

        val machines = assertIs<DataResult.Content<ComputerListSummary>>(client.machines(serverId)).data
        assertEquals(1, machines.machineCount)
        assertEquals("0.0.62", machines.latestComputerVersion)
        val firstMachine = machines.machines.single()
        assertEquals(ComputerStatus.Online, firstMachine.status)
        assertEquals(7L, firstMachine.statusVersion)
        assertEquals("sk_machine_abc", firstMachine.apiKeyPrefix)
        assertEquals(listOf("claude", "codex"), firstMachine.runtimes)
        assertEquals(true, firstMachine.isComputer)
        assertEquals("0.0.61", firstMachine.computerVersion)
        assertEquals("Runs production agents", firstMachine.description)
        assertEquals("2026-06-14T02:00:00.000Z", firstMachine.lastHeartbeat)
        assertEquals("2026-05-01T00:00:00.000Z", firstMachine.createdAt)

        assertEquals("machine-1", assertIs<DataResult.Content<ComputerRegistrationSummary>>(client.registerMachine(serverId, "Maria")).data.machine.id)
        assertEquals("Maria Laptop", assertIs<DataResult.Content<ComputerSummary>>(client.renameMachine(serverId, "machine-1", "Maria Laptop")).data.name)
        assertEquals(
            "Build host",
            assertIs<DataResult.Content<ComputerSummary>>(
                client.updateMachineDescription(serverId, "machine-1", "Build and release host")
            ).data.description
        )
        assertEquals(true, assertIs<DataResult.Content<ComputerCommandResult>>(client.deleteMachine(serverId, "machine-1")).data.ok)
        assertEquals("sk_machine_1", assertIs<DataResult.Content<ComputerApiKeyRotationSummary>>(client.rotateMachineKey(serverId, "machine-1")).data.apiKeyPrefix)
        assertEquals(2, assertIs<DataResult.Content<ComputerWorkspacePage>>(client.machineWorkspaces(serverId, "machine-1")).data.itemCount)
        val runtimeModels = assertIs<DataResult.Content<ComputerRuntimeModelsSummary>>(client.runtimeModels(serverId, "machine-1", "claude")).data
        assertEquals("sonnet", runtimeModels.defaultModel)
        assertEquals(listOf("sonnet", "opus"), runtimeModels.models.map { it.id })
        assertEquals(listOf("Claude Sonnet", "Claude Opus"), runtimeModels.models.map { it.label })
        assertEquals(listOf("launchable", null), runtimeModels.models.map { it.verified })
        assertEquals(
            listOf("low", "medium", "high", "xhigh"),
            runtimeModels.models.first().supportedReasoningEfforts
        )
        assertEquals("medium", runtimeModels.models.first().defaultReasoningEffort)
        // Not reported (no key) is null, never "takes no effort" (slock #15162).
        assertEquals(null, runtimeModels.models.last().supportedReasoningEfforts)
        assertEquals(null, runtimeModels.models.last().defaultReasoningEffort)
        val runtimeCatalog =
            assertIs<DataResult.Content<SharedCreateAgentRuntimeCatalog>>(
                client.runtimeOptions(serverId, "machine-1")
            ).data
        val builtIn = runtimeCatalog.options.single { it.runtimeId == "builtin" }
        assertEquals(true, builtIn.runtimeFormV2)
        assertEquals(true, builtIn.selectable)
        assertEquals(false, runtimeCatalog.options.single { it.runtimeId == "codex" }.runtimeFormV2)
        assertEquals(true, assertIs<DataResult.Content<ComputerCommandResult>>(client.deleteMachineWorkspace(serverId, "machine-1", "agent-old")).data.ok)

        assertEquals(
            listOf(
                "GET servers/server-1/machines",
                """POST servers/server-1/machines body={"name":"Maria"}""",
                """PATCH servers/server-1/machines/machine-1 body={"name":"Maria Laptop"}""",
                """PATCH servers/server-1/machines/machine-1 body={"description":"Build and release host"}""",
                "DELETE servers/server-1/machines/machine-1",
                "POST servers/server-1/machines/machine-1/rotate-key",
                "GET servers/server-1/machines/machine-1/workspaces",
                "GET servers/server-1/machines/machine-1/runtime-models/claude",
                "GET servers/server-1/machines/machine-1/runtime-options",
                "DELETE servers/server-1/machines/machine-1/workspaces/agent-old"
            ),
            transport.calls
        )
    }

    @Test
    fun upgradeFlagMapsFromTheServerPolicyDecisionForComputersOnly() = runPortableCoroutineTest {
        // Wire fields per botiverse/slock c1105a176: MachineReadModel (services/machineReadModel.ts) and the
        // GET /servers/:id/machines projection (routes/servers.ts) that adds computerUpgradeAvailable.
        val body =
            """
            {"machines":[
              {"id":"c-1","name":"Studio","status":"online","isComputer":true,"computerVersion":"1.0.0",
               "computerUpgradeAvailable":true,"agentUptimeSlowdown":true,"userId":"user-1","computerAttachedByCurrentUser":true,"agentCount":2},
              {"id":"c-2","name":"Laptop","status":"offline","isComputer":true,"computerVersion":"0.1.0",
               "computerUpgradeAvailable":false,"userId":"user-2","computerAttachedByCurrentUser":false,"agentCount":0},
              {"id":"d-1","name":"Daemon","status":"online","isComputer":false,"daemonVersion":"0.1.0",
               "computerUpgradeAvailable":null,"agentUptimeSlowdown":null,"userId":"user-3","computerAttachedByCurrentUser":false,"agentCount":1}
            ],"latestDaemonVersion":null,"latestComputerVersion":"9.9.9"}
            """.trimIndent()
        val summary =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = body)).machines(ServerId("server-1"), DataRequestPriority.Visible)
            ).data
        val snapshots = summary.machines.map { it.toSettingsComputerSnapshot() }.associateBy { it.id }

        assertEquals(true, snapshots.getValue("c-1").upgradeAvailable)
        assertEquals(false, snapshots.getValue("c-2").upgradeAvailable)
        assertEquals(false, snapshots.getValue("d-1").upgradeAvailable)
        // slock #19674 @ 64b759c4c: additive; null for a raw daemon, absent from older servers.
        assertEquals(true, snapshots.getValue("c-1").agentUptimeSlowdown)
        assertEquals(null, snapshots.getValue("c-2").agentUptimeSlowdown)
        assertEquals(null, snapshots.getValue("d-1").agentUptimeSlowdown)
        assertEquals("user-1", snapshots.getValue("c-1").creatorUserId)
        assertEquals(true, snapshots.getValue("c-1").attachedByCurrentUser)
        assertEquals(2, snapshots.getValue("c-1").agentCount)
        assertEquals(1, snapshots.getValue("d-1").agentCount)
    }

    @Test
    fun runtimeVersionsMapTheReadModelRecordPerRuntime() = runPortableCoroutineTest {
        // Wire shape per botiverse/slock f9d094481 (staging): services/machineReadModel.ts
        // `MachineReadModel.runtimeVersions: Record<string, string>` (buildMachineReadModel returns
        // `runtimeVersions`), spread into each GET /servers/:id/machines row by routes/servers.ts. The
        // values are the daemon's `ready.runtimeVersions`, the CLI's own version line
        // (packages/daemon/src/agentProcessManager.claude.test.ts: "2.1.59 (Claude Code)").
        val body =
            """
            {"machines":[
              {"id":"c-1","name":"max","status":"online","isComputer":true,"computerVersion":"1.0.51",
               "runtimes":["claude","codex"],"runtimeVersions":{"claude":"2.1.304 (Claude Code)","codex":" 0.75.1 ","kimi":""}},
              {"id":"c-2","name":"Laptop","status":"offline","isComputer":true,"computerVersion":"0.1.0","runtimes":[],"runtimeVersions":{}}
            ],"latestDaemonVersion":null,"latestComputerVersion":"9.9.9"}
            """.trimIndent()
        val summary =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = body)).machines(ServerId("server-1"), DataRequestPriority.Visible)
            ).data
        val snapshots = summary.machines.map { it.toSettingsComputerSnapshot() }.associateBy { it.id }

        assertEquals(mapOf("claude" to "2.1.304 (Claude Code)", "codex" to "0.75.1"), snapshots.getValue("c-1").runtimeVersions)
        assertEquals(emptyMap(), snapshots.getValue("c-2").runtimeVersions)
    }

    @Test
    fun machineCreatorMapsTheServerCreatorSummaryOrNone() = runPortableCoroutineTest {
        // Wire shape per botiverse/slock 0e4aeb3af: GET /servers/:id/machines (routes/servers.ts) sends
        // `creator: computerLinkedMachineCreators.get(m.id) ?? null`, a ComputerCreatorSummary
        // (services/computerCredentialService.ts) `{type:"human", id, name, displayName|null, avatarUrl|null, gravatarHash}`.
        val body =
            """
            {"machines":[
              {"id":"c-1","name":"Studio","status":"online","isComputer":true,"computerVersion":"1.0.0",
               "creator":{"type":"human","id":"user-1","name":"artin","displayName":"Artin","avatarUrl":"https://cdn.raft.build/avatars/user-1.png",
               "gravatarHash":"9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"}},
              {"id":"c-2","name":"Laptop","status":"offline","isComputer":true,"computerVersion":"0.1.0",
               "creator":{"type":"human","id":"user-2","name":"maria","displayName":null,"avatarUrl":null,"gravatarHash":"abc123"}},
              {"id":"c-3","name":"Spare","status":"offline","isComputer":true,"computerVersion":"0.1.0","creator":null},
              {"id":"d-1","name":"Daemon","status":"online","isComputer":false,"daemonVersion":"0.1.0","creator":null}
            ],"latestDaemonVersion":null,"latestComputerVersion":"9.9.9"}
            """.trimIndent()
        val summary =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = body)).machines(ServerId("server-1"), DataRequestPriority.Visible)
            ).data
        val snapshots = summary.machines.map { it.toSettingsComputerSnapshot() }.associateBy { it.id }

        assertEquals(
            SettingsComputerCreatorSnapshot(
                id = "user-1",
                name = "artin",
                displayName = "Artin",
                avatarUrl = "https://cdn.raft.build/avatars/user-1.png",
                gravatarHash = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
            ),
            snapshots.getValue("c-1").creator
        )
        assertEquals(
            SettingsComputerCreatorSnapshot(id = "user-2", name = "maria", displayName = null, avatarUrl = null, gravatarHash = "abc123"),
            snapshots.getValue("c-2").creator
        )
        assertEquals(null, snapshots.getValue("c-3").creator)
        assertEquals(null, snapshots.getValue("d-1").creator)
    }

    @Test
    fun attentionLoginItemsBecomeTheUsageCellsSteps() = runPortableCoroutineTest {
        // Wire shape per botiverse/slock 9d710a10a: routes/servers.ts GET /:id/machines adds
        // `attention: computerAttentionForViewer(...)`, a ReadinessAttention `{count, items, waitingAgents}`
        // (packages/shared/src/readiness.ts). Items as web computersRackRuntimeUsage.behavior.test.tsx
        // (#14602) sends them; a guest's item has no code or resource; an older server sends none.
        val body =
            """
            {"machines":[
              {"id":"hetzner","name":"Hetzner","status":"online","isComputer":true,"runtimes":["claude","codex"],
               "attention":{"count":1,"items":[{"code":"verification_required","resource":{"kind":"login","key":"shared:claude"},
                 "actor":"computer_owner","actorName":"Olive","action":"verify_account","agentIds":["a1"],"agentCount":1}],"waitingAgents":0}},
              {"id":"signed-out","name":"Signed out","status":"online","isComputer":true,"runtimes":["codex"],
               "attention":{"count":3,"items":[
                 {"code":"signed_out","resource":{"kind":"login","key":"shared:codex"},"actor":"computer_owner","action":"sign_in","agentIds":["a2"],"agentCount":1},
                 {"code":"verification_required","resource":{"kind":"login","key":"agent:a3"},"actor":"agent_owner","action":"verify_account","agentIds":["a3"],"agentCount":1},
                 {"code":"signed_out","resource":{"kind":"login","key":"shared:claude"},"actor":"computer_owner","action":"sign_in","agentIds":[],"agentCount":0},
                 {"code":"computer_update_available","resource":{"kind":"computer"},"actor":"computer_owner","action":"update_computer","agentCount":0},
                 {"code":"made_up","resource":{"kind":"login","key":"shared:grok"},"actor":"computer_owner","action":"fix","agentIds":["a4"],"agentCount":1},
                 "not an item"
               ],"waitingAgents":0}},
              {"id":"mbp","name":"MBP","status":"online","isComputer":true,"runtimes":["claude"],
               "attention":{"count":1,"items":[{"actor":"computer_owner","actorName":"Olive","action":"fix","agentCount":1}],"waitingAgents":0}},
              {"id":"clear","name":"Clear","status":"online","isComputer":true,"computerUpgradeAvailable":true,"runtimes":["claude"],
               "attention":{"count":0,"items":[],"waitingAgents":0}},
              {"id":"old","name":"Old server","status":"online","isComputer":true,"runtimes":["claude"]}
            ],"latestDaemonVersion":null,"latestComputerVersion":"1.25.0"}
            """.trimIndent()
        val machines =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = body)).machines(ServerId("server-1"), DataRequestPriority.Visible)
            ).data.machines.associateBy { it.id }

        assertEquals(listOf(ComputerLoginStep("claude", ComputerLoginStepAction.VerifyAccount)), machines.getValue("hetzner").loginSteps)
        // Only a machine login (`shared:`) holding an agent, with a step the cell shows.
        assertEquals(listOf(ComputerLoginStep("codex", ComputerLoginStepAction.SignIn)), machines.getValue("signed-out").loginSteps)
        // A viewer who may not see the reason gets no code: no step.
        assertEquals(emptyList(), machines.getValue("mbp").loginSteps)
        assertEquals(emptyList(), machines.getValue("clear").loginSteps)
        assertEquals(null, machines.getValue("old").loginSteps)
        // Server attention.count > 0 verdict (slock #15534, web `serverNeedsAttention`): present
        // even when items have no code (guest/non-owner), false at count == 0, null when absent.
        assertEquals(true, machines.getValue("hetzner").serverNeedsAttention)
        assertEquals(true, machines.getValue("signed-out").serverNeedsAttention)
        assertEquals(true, machines.getValue("mbp").serverNeedsAttention)
        assertEquals(false, machines.getValue("clear").serverNeedsAttention)
        assertEquals(null, machines.getValue("old").serverNeedsAttention)
        assertEquals(
            listOf(ComputerLoginStep("claude", ComputerLoginStepAction.VerifyAccount)),
            machines.getValue("hetzner").toSettingsComputerSnapshot().loginSteps
        )
        assertEquals(emptyList(), machines.getValue("old").toSettingsComputerSnapshot().loginSteps)
        assertEquals(true, machines.getValue("hetzner").toSettingsComputerSnapshot().serverNeedsAttention)
        assertEquals(false, machines.getValue("clear").toSettingsComputerSnapshot().serverNeedsAttention)
        assertEquals(null, machines.getValue("old").toSettingsComputerSnapshot().serverNeedsAttention)
        // Full attention summary (slock #14587 / #14602): parsed into ComputerReadinessAttention and preserved on snapshot.
        val hetznerAttention = machines.getValue("hetzner").attention
        assertEquals(1, hetznerAttention?.count)
        assertEquals("verification_required", hetznerAttention?.items?.single()?.code)
        assertEquals("Olive", hetznerAttention?.items?.single()?.actorName)
        assertEquals(hetznerAttention, machines.getValue("hetzner").toSettingsComputerSnapshot().attention)
        assertNull(machines.getValue("old").attention)
        assertNull(machines.getValue("old").readiness)
    }

    @Test
    fun diskAndMemoryStatusMapFromTheMachineReadModel() = runPortableCoroutineTest {
        // Wire shape per botiverse/slock 424c5203: services/machineReadModel.ts sends
        // `diskStatus: status === "online" ? diskStatus : null` and the same for `memoryStatus`,
        // each a MachineDiskStatus / MachineMemoryStatus `{availableBytes, totalBytes}`
        // (packages/shared/src/index.ts). Computers older than the memory report (#11032) send
        // `memoryStatus: null`; an older server leaves both out.
        val body =
            """
            {"machines":[
              {"id":"c-1","name":"Studio Mac","status":"online","isComputer":true,"agentCount":3,
               "diskStatus":{"availableBytes":128849018880,"totalBytes":536870912000},
               "memoryStatus":{"availableBytes":12884901888,"totalBytes":34359738368}},
              {"id":"c-2","name":"Lab Box","status":"online","isComputer":true,"agentCount":1,
               "diskStatus":{"availableBytes":64424509440,"totalBytes":256060514304},"memoryStatus":null},
              {"id":"c-3","name":"Build Box","status":"offline","isComputer":true,"agentCount":0,"diskStatus":null,"memoryStatus":null},
              {"id":"c-4","name":"Old Server Row","status":"online","isComputer":true},
              {"id":"c-5","name":"Bad Report","status":"online","isComputer":true,
               "diskStatus":{"availableBytes":-1,"totalBytes":0},"memoryStatus":{"availableBytes":1}},
              {"id":"c-6","name":"Over Report","status":"online","isComputer":true,
               "diskStatus":{"availableBytes":2048,"totalBytes":1024},"memoryStatus":null}
            ],"latestDaemonVersion":null,"latestComputerVersion":"1.0.53"}
            """.trimIndent()
        val machines =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = body)).machines(ServerId("server-1"), DataRequestPriority.Visible)
            ).data.machines.associateBy { it.id }

        assertEquals(ComputerSizeStatus(availableBytes = 128849018880.0, totalBytes = 536870912000.0), machines.getValue("c-1").diskStatus)
        assertEquals(ComputerSizeStatus(availableBytes = 12884901888.0, totalBytes = 34359738368.0), machines.getValue("c-1").memoryStatus)
        assertEquals(3, machines.getValue("c-1").agentCount)
        assertEquals(64424509440.0, machines.getValue("c-2").diskStatus?.availableBytes)
        assertEquals(null, machines.getValue("c-2").memoryStatus)
        assertEquals(null, machines.getValue("c-3").diskStatus)
        assertEquals(null, machines.getValue("c-4").diskStatus)
        assertEquals(null, machines.getValue("c-4").memoryStatus)
        // Web readableDiskStatus: no positive total or a negative free size is not shown.
        assertEquals(null, machines.getValue("c-5").diskStatus)
        assertEquals(null, machines.getValue("c-5").memoryStatus)
        // Web #11855: more free than total is unreadable too (it would read a negative "% used").
        assertEquals(null, machines.getValue("c-6").diskStatus)
    }

    @Test
    fun hostProviderMapsFromTheMachineReadModelAndIsNullWhenAbsent() = runPortableCoroutineTest {
        // botiverse/slock packages/server/src/services/machineReadModel.ts:
        // `hostProvider: isHostProvider(machine.hostProvider) ? machine.hostProvider : null`
        // (packages/shared/src/index.ts HOST_PROVIDER_LABELS); an older server leaves it out.
        val body =
            """
            {"machines":[
              {"id":"c-1","name":"hetzner-ax42-1","status":"online","isComputer":true,"hostProvider":"hetzner"},
              {"id":"c-2","name":"mac-studio","status":"online","isComputer":true,"hostProvider":null},
              {"id":"c-3","name":"old-server","status":"offline","isComputer":true},
              {"id":"c-4","name":"blank","status":"online","isComputer":true,"hostProvider":"  "}
            ]}
            """.trimIndent()
        val machines =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = body)).machines(ServerId("server-1"), DataRequestPriority.Visible)
            ).data.machines.associateBy { it.id }
        val expected = mapOf("c-1" to "hetzner", "c-2" to null, "c-3" to null, "c-4" to null)
        expected.forEach { (id, provider) ->
            assertEquals(provider, machines.getValue(id).hostProvider, id)
            assertEquals(provider, machines.getValue(id).toSettingsComputerSnapshot().hostProvider, id)
        }
    }

    @Test
    fun sameMachineGroupMapsFromMachineListSyncRowAndSettingsParser() = runPortableCoroutineTest {
        // botiverse/slock #10082 (`computer_host_identity_v0`): opaque per-response label shared
        // by Computers on the same physical machine; null when alone, absent when the flag is off.
        val body =
            """
            {"machines":[
              {"id":"c-1","name":"Alpha","status":"online","isComputer":true,"sameMachineGroup":"machine-1"},
              {"id":"c-2","name":"Beta","status":"online","isComputer":true,"sameMachineGroup":"machine-1"},
              {"id":"c-3","name":"Alone","status":"online","isComputer":true,"sameMachineGroup":null},
              {"id":"c-4","name":"FlagOff","status":"offline","isComputer":true},
              {"id":"c-5","name":"Blank","status":"online","isComputer":true,"sameMachineGroup":"   "}
            ]}
            """.trimIndent()
        val machines =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = body)).machines(ServerId("server-1"), DataRequestPriority.Visible)
            ).data.machines.associateBy { it.id }
        val expected = mapOf("c-1" to "machine-1", "c-2" to "machine-1", "c-3" to null, "c-4" to null, "c-5" to null)
        expected.forEach { (id, group) ->
            assertEquals(group, machines.getValue(id).sameMachineGroup, id)
            assertEquals(group, machines.getValue(id).toSettingsComputerSnapshot().sameMachineGroup, id)
        }

        val syncGrouped =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"c-6","name":"Gamma","status":"online","isComputer":true,"sameMachineGroup":"machine-2"}"""
                ) as kotlinx.serialization.json.JsonObject
            )
        assertEquals("machine-2", syncGrouped?.sameMachineGroup)
        val syncAlone =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"c-7","name":"Solo","status":"online","isComputer":true,"sameMachineGroup":null}"""
                ) as kotlinx.serialization.json.JsonObject
            )
        assertNull(syncAlone?.sameMachineGroup)

        val parsed = parseSharedSettingsComputers(body)
        assertEquals(
            expected,
            parsed?.computers?.associate { it.id to it.sameMachineGroup }
        )
    }

    @Test
    fun memberOwnComputerPlacementEditorCanCreateAgentsAndCanAddComputerParse() = runPortableCoroutineTest {
        // botiverse/slock #20326: list-level `canAddComputer` and per-machine `placementEditor` + `canCreateAgents`.
        val body =
            """
            {"canAddComputer":true,"machines":[
              {"id":"c-member","name":"Lin Mac","status":"online","isComputer":true,"placementEditor":"attacher","canCreateAgents":true,"allowedUserIds":["u-lin"]},
              {"id":"c-admin","name":"Shared Box","status":"online","isComputer":true,"placementEditor":"admins","canCreateAgents":false},
              {"id":"c-unknown","name":"Legacy","status":"offline","isComputer":true,"placementEditor":"future_mode"}
            ]}
            """.trimIndent()
        val list =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = body)).machines(ServerId("server-1"), DataRequestPriority.Visible)
            ).data
        assertEquals(true, list.canAddComputer)
        val byId = list.machines.associateBy { it.id }
        assertEquals("attacher", byId.getValue("c-member").placementEditor)
        assertTrue(byId.getValue("c-member").isMemberOwnComputer)
        assertEquals(true, byId.getValue("c-member").canCreateAgents)
        assertEquals("admins", byId.getValue("c-admin").placementEditor)
        assertFalse(byId.getValue("c-admin").isMemberOwnComputer)
        assertEquals(false, byId.getValue("c-admin").canCreateAgents)
        assertNull(byId.getValue("c-unknown").placementEditor)
        assertNull(byId.getValue("c-unknown").canCreateAgents)

        val snap = assertNotNull(parseSharedSettingsComputers(body))
        assertEquals(true, snap.canAddComputer)
        assertEquals(true, snap.serverCanAddComputer)
        val snapById = snap.computers.associateBy { it.id }
        assertTrue(snapById.getValue("c-member").isMemberOwnComputer)
        assertEquals(true, snapById.getValue("c-member").canCreateAgents)
        assertEquals("admins", snapById.getValue("c-admin").placementEditor)
        assertEquals(false, snapById.getValue("c-admin").canCreateAgents)

        val legacySnap = assertNotNull(parseSharedSettingsComputers("""{"machines":[]}"""))
        assertNull(legacySnap.serverCanAddComputer)
        assertFalse(legacySnap.canAddComputer)
    }

    @Test
    fun installerRepairAndUpgradeFailureHintsMapFromTheMachineList() = runPortableCoroutineTest {
        // botiverse/slock 11504c9eae82d84887b9bc49b1289e9f9317590f (#15061):
        // routes/servers.ts GET /:id/machines `installerRepairHint` and
        // computerUpgradeRequestService.ts `failureHint` (packages/shared/src/index.ts
        // ComputerInstallerRepairHint / ComputerUpgradeFailureHint); unknown reasons are no hint.
        val body =
            """
            {"machines":[
              {"id":"c-1","name":"a","status":"online","isComputer":true,"installerRepairHint":{"reason":"unrecovered_operation"},
               "upgradeRequest":{"id":"u1","targetVersion":"1.0.53","requestedAt":"2026-11-10T00:00:00Z","state":"failed","observedVersion":"1.0.49",
                 "failureHint":{"reason":"unsafe_kill_mode","unit":"raft.service","killMode":"process","scope":"user"}}},
              {"id":"c-2","name":"b","status":"online","isComputer":true,"installerRepairHint":{"reason":"something_new"},
               "upgradeRequest":{"id":"u2","targetVersion":"1.0.53","requestedAt":"2026-11-10T00:00:00Z","state":"failed","failureHint":{"reason":"later"}}},
              {"id":"c-3","name":"c","status":"online","isComputer":true,"installerRepairHint":null},
              {"id":"c-4","name":"d","status":"online","isComputer":true,
               "upgradeRequest":{"id":"u4","targetVersion":"1.25.4","requestedAt":"2026-11-15T12:00:00.000Z","state":"failed","observedVersion":"1.25.3",
                 "failureHint":{"reason":"earlier_recovery_pending"}}}
            ]}
            """.trimIndent()
        val machines =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = body)).machines(ServerId("server-1"), DataRequestPriority.Visible)
            ).data.machines.associateBy { it.id }.mapValues { it.value.toSettingsComputerSnapshot() }
        assertEquals("unrecovered_operation", machines.getValue("c-1").installerRepairHint)
        assertEquals(
            SettingsComputerUpgradeFailureHintSnapshot(reason = "unsafe_kill_mode", unit = "raft.service", killMode = "process", scope = "user"),
            machines.getValue("c-1").upgradeRequest?.failureHint,
        )
        assertEquals("1.0.49", machines.getValue("c-1").upgradeRequest?.observedVersion)
        assertEquals(null, machines.getValue("c-2").installerRepairHint)
        assertEquals(null, machines.getValue("c-2").upgradeRequest?.failureHint)
        assertEquals(null, machines.getValue("c-3").installerRepairHint)
        assertEquals(
            SettingsComputerUpgradeFailureHintSnapshot(reason = "earlier_recovery_pending"),
            machines.getValue("c-4").upgradeRequest?.failureHint,
        )
    }

    @Test
    fun anUpgradeScopeRefusalMapsOnlyFromOkFalse() = runPortableCoroutineTest {
        // botiverse/slock #15243: routes/servers.ts GET /:id/machines `upgradeScope` (shared
        // ComputerUpgradeScopeUnavailable `{ ok: false, reason }`); absent or anything else = not refused.
        val body =
            """
            {"machines":[
              {"id":"c-1","name":"a","status":"online","isComputer":true,"upgradeScope":{"ok":false,"reason":"Failed to start transient scope unit: Access denied"}},
              {"id":"c-2","name":"b","status":"online","isComputer":true,"upgradeScope":null},
              {"id":"c-3","name":"c","status":"online","isComputer":true,"upgradeScope":{"ok":true}},
              {"id":"c-4","name":"d","status":"online","isComputer":true}
            ]}
            """.trimIndent()
        val machines =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = body)).machines(ServerId("server-1"), DataRequestPriority.Visible)
            ).data.machines.associateBy { it.id }.mapValues { it.value.toSettingsComputerSnapshot() }
        assertEquals(true, machines.getValue("c-1").upgradeScopeRefused)
        assertEquals(false, machines.getValue("c-2").upgradeScopeRefused)
        assertEquals(false, machines.getValue("c-3").upgradeScopeRefused)
        assertEquals(false, machines.getValue("c-4").upgradeScopeRefused)
    }

    @Test
    fun typedComputersApiAcceptsRawRowShapeForRename() = runPortableCoroutineTest {
        // Server returns the raw machines DB row for PATCH (no status / statusVersion
        // enrichment). The typed API must accept this shape, NOT flag it as contract
        // mismatch, and still produce a ComputerSummary with name + id propagated.
        val transport = RecordingComputersApi(
            renameBody = """{"id":"machine-1","name":"Maria Laptop","description":"Build host","apiKeyPrefix":"sk_machine_abc","hostname":"maria.local","createdAt":"2026-05-01T00:00:00.000Z"}"""
        )
        val client = RaftComputersApiClient(transport)
        val serverId = ServerId("server-1")

        val renamed = assertIs<DataResult.Content<ComputerSummary>>(client.renameMachine(serverId, "machine-1", "Maria Laptop")).data
        assertEquals("machine-1", renamed.id)
        assertEquals("Maria Laptop", renamed.name)
        assertEquals("sk_machine_abc", renamed.apiKeyPrefix)
        assertEquals("Build host", renamed.description)
        assertEquals(ComputerStatus.Unknown, renamed.status)
        assertEquals(0L, renamed.statusVersion)
    }

    @Test
    fun typedComputersApiMapsHttpErrorsToStructuredCodes() = runPortableCoroutineTest {
        // 307 fly-replay, 400 bad request, 409 has-agents, 503 machine offline each
        // produce a specific structured error code so the Settings page can show
        // human-readable copy instead of "http_307".
        val transport = RecordingComputersApi()
        val client = RaftComputersApiClient(transport)
        val serverId = ServerId("server-1")

        transport.respond = { code -> HomeNetworkResponse(code = code, bodyText = """{"error":"x"}""") }
        val replayError = assertIs<DataResult.Error>(client.machineWorkspaces(serverId, "m")).error
        assertEquals("machine_offline_replay", replayError.code)
        assertEquals(true, replayError.retryable)
        assertEquals("x", replayError.serverMessage)
        assertEquals("computer_bad_request", assertIs<DataResult.Error>(client.renameMachine(serverId, "m", "n")).error.code)
        assertEquals(false, assertIs<DataResult.Error>(client.renameMachine(serverId, "m", "n")).error.retryable)
        assertEquals("computer_bad_request", assertIs<DataResult.Error>(client.updateMachineDescription(serverId, "m", "d")).error.code)
        assertEquals("computer_has_agents", assertIs<DataResult.Error>(client.deleteMachine(serverId, "m")).error.code)
        assertEquals(false, assertIs<DataResult.Error>(client.deleteMachine(serverId, "m")).error.retryable)
        val forbidden = assertIs<DataResult.NoPermission>(client.machines(serverId)).blocker
        assertEquals("server_forbidden", forbidden.code)
        assertEquals("x", forbidden.serverMessage)
    }

    @Test
    fun runtimeOptionsAcceptAdditiveServerFields() = runPortableCoroutineTest {
        // Hands c453ba5f: runtime-options rows are decoded leniently, so a key this client does not know
        // (a future hint, or the v1 `formDefinitionRef` this client no longer reads) never fails the catalog.
        val serverId = ServerId("server-1")
        val withFutureKeys =
            canonicalRuntimeOptionsBody
                .replace("{\"context\":\"new_agent\"", "{\"generatedAt\":\"2026-10-09T00:00:00Z\",\"context\":\"new_agent\"")
                .replace("\"runtimeId\":\"codex\",", "\"runtimeId\":\"codex\",\"someFutureHint\":{\"a\":1},")
                .replace(
                    "\"runtimeFormV2\":{\"protocolVersion\":2}",
                    "\"runtimeFormV2\":{\"protocolVersion\":2}," +
                        "\"formDefinitionRef\":{\"protocolVersion\":1,\"runtimeId\":\"builtin\",\"schemaVersion\":\"builtin-pi.create.v3\"}"
                )
        check("someFutureHint" in withFutureKeys && "generatedAt" in withFutureKeys && "formDefinitionRef" in withFutureKeys)
        val catalog =
            assertIs<DataResult.Content<SharedCreateAgentRuntimeCatalog>>(
                RaftComputersApiClient(RecordingComputersApi(runtimeOptionsBody = withFutureKeys))
                    .runtimeOptions(serverId, "machine-1")
            ).data
        assertEquals(listOf("codex", "builtin"), catalog.options.map { it.runtimeId })
        assertEquals(true, catalog.options.single { it.runtimeId == "builtin" }.runtimeFormV2)
    }

    @Test
    fun runtimeFormV2MarkerIsReadOnlyForProtocolVersion2() = runPortableCoroutineTest {
        // slock runtimeAdmissionService: the marker is `{ protocolVersion: 2 }`; any other version is not a v2 form.
        val v3 = canonicalRuntimeOptionsBody.replace("\"runtimeFormV2\":{\"protocolVersion\":2}", "\"runtimeFormV2\":{\"protocolVersion\":3}")
        check(v3 != canonicalRuntimeOptionsBody)
        val catalog =
            assertIs<DataResult.Content<SharedCreateAgentRuntimeCatalog>>(
                RaftComputersApiClient(RecordingComputersApi(runtimeOptionsBody = v3)).runtimeOptions(ServerId("server-1"), "machine-1")
            ).data
        assertEquals(false, catalog.options.single { it.runtimeId == "builtin" }.runtimeFormV2)
    }

    @Test
    fun agentRuntimeOptionsKeepTheServersRowsForAnExistingAgent() = runPortableCoroutineTest {
        // slock d759141c94 runtimeAdmissionService.test.ts: a deprecated current runtime is
        // `grandfathered_current` + `admissionReason: "deprecated"` and still selectable; a revived one
        // (Antigravity, OAR flag on) is an ordinary available_for_new row; the current row of a runtime
        // the server still offers is `current: true` and selectable.
        val api = RecordingComputersApi(agentRuntimeOptionsBody = canonicalAgentRuntimeOptionsBody)
        val options =
            assertIs<DataResult.Content<ExistingAgentRuntimeOptions>>(
                RaftComputersApiClient(api).agentRuntimeOptions(ServerId("server-1"), "agent-1")
            ).data
        assertEquals(listOf("GET agents/agent-1/runtime-options"), api.calls)
        assertEquals("machine-1", options.machineId)
        assertEquals(listOf("claude", "antigravity", "copilot"), options.options.map { it.runtimeId })
        val copilot = options.options.single { it.runtimeId == "copilot" }
        assertTrue(copilot.current && copilot.canSelectInThisContext && copilot.deprecatedHere)
        assertEquals(copilot, options.currentRow("copilot"))
        assertNull(options.currentRow("claude"), "claude's row is not current")
        val antigravity = options.options.single { it.runtimeId == "antigravity" }
        assertTrue(antigravity.canSelectInThisContext && !antigravity.deprecatedHere && antigravity.runtimeFormV2)

        val onClaude =
            canonicalAgentRuntimeOptionsBody
                .replace("\"runtimeId\":\"claude\",\"capabilityStatus\":\"available\",\"admissionStatus\":\"available_for_new\",\"admissionReason\":null,\"current\":false", "\"runtimeId\":\"claude\",\"capabilityStatus\":\"available\",\"admissionStatus\":\"available_for_new\",\"admissionReason\":null,\"current\":true")
        check(onClaude != canonicalAgentRuntimeOptionsBody)
        val claude =
            assertIs<DataResult.Content<ExistingAgentRuntimeOptions>>(
                RaftComputersApiClient(RecordingComputersApi(agentRuntimeOptionsBody = onClaude)).agentRuntimeOptions(ServerId("server-1"), "agent-1")
            ).data.currentRow("claude")
        assertEquals(false, claude?.deprecatedHere)

        // An agent without a computer here: `machineId: null`, rows still read.
        val noComputer = canonicalAgentRuntimeOptionsBody.replace("\"machineId\":\"machine-1\"", "\"machineId\":null")
        assertNull(
            assertIs<DataResult.Content<ExistingAgentRuntimeOptions>>(
                RaftComputersApiClient(RecordingComputersApi(agentRuntimeOptionsBody = noComputer)).agentRuntimeOptions(ServerId("server-1"), "agent-1")
            ).data.machineId
        )
        // Another context's answer is not this agent's rows.
        val wrongContext = canonicalAgentRuntimeOptionsBody.replace("\"existing_agent\"", "\"new_agent\"")
        assertEquals(
            "agent_runtime_options_contract_mismatch",
            assertIs<DataResult.Error>(
                RaftComputersApiClient(RecordingComputersApi(agentRuntimeOptionsBody = wrongContext)).agentRuntimeOptions(ServerId("server-1"), "agent-1")
            ).error.code
        )
    }

    @Test
    fun agentRuntimeOptionsAcceptSelectableCurrentRuntimeWhenComputerOfflineOrMissingCli() = runPortableCoroutineTest {
        val body =
            """{"context":"existing_agent","agentId":"agent-1","machineId":"machine-1","options":[""" +
                """{"runtimeId":"cursor","capabilityStatus":"not_installed","admissionStatus":"available_for_new","admissionReason":null,"current":true,"availableForNew":true,"manageableForCurrentAgent":true,"canSelectInThisContext":true,"runtimeFormV2":{"protocolVersion":2}},""" +
                """{"runtimeId":"builtin","capabilityStatus":"update_required","admissionStatus":"available_for_new","admissionReason":null,"current":true,"availableForNew":true,"manageableForCurrentAgent":true,"canSelectInThisContext":true,"runtimeFormV2":{"protocolVersion":2}},""" +
                """{"runtimeId":"copilot","capabilityStatus":"not_installed","admissionStatus":"grandfathered_current","admissionReason":"deprecated","current":true,"availableForNew":false,"manageableForCurrentAgent":true,"canSelectInThisContext":true,"runtimeFormV2":{"protocolVersion":2}},""" +
                """{"runtimeId":"claude","capabilityStatus":"not_installed","admissionStatus":"available_for_new","admissionReason":null,"current":true,"availableForNew":true,"manageableForCurrentAgent":false,"canSelectInThisContext":false,"runtimeFormV2":{"protocolVersion":2}},""" +
                """{"runtimeId":"pi","capabilityStatus":"not_installed","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":false,"canSelectInThisContext":true,"runtimeFormV2":{"protocolVersion":2}},""" +
                """{"runtimeId":"grok","capabilityStatus":"not_installed","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":false,"canSelectInThisContext":false,"runtimeFormV2":{"protocolVersion":2}}""" +
                """]}"""
        val options =
            assertIs<DataResult.Content<ExistingAgentRuntimeOptions>>(
                RaftComputersApiClient(RecordingComputersApi(agentRuntimeOptionsBody = body)).agentRuntimeOptions(ServerId("server-1"), "agent-1")
            ).data
        assertEquals(listOf("cursor", "builtin", "copilot", "claude", "grok"), options.options.map { it.runtimeId })
        val cursor = options.currentRow("cursor")
        assertTrue(cursor != null && cursor.canSelectInThisContext && cursor.capabilityStatus == "not_installed")
        val copilot = options.currentRow("copilot")
        assertTrue(copilot != null && copilot.canSelectInThisContext && copilot.deprecatedHere)
        val claude = options.currentRow("claude")
        assertTrue(claude != null && !claude.canSelectInThisContext)
    }

    @Test
    fun runtimeOptionsDecodePerComputerRaftCapabilitiesLeniently() = runPortableCoroutineTest {
        // slock #16178 (`docs/contracts/runtime-capabilities.md`): `option.raftCapabilities` carries
        // the 3 picker flags, `source` ("machine" | "default"), and optional `internal` diagnostics.
        // Absent or malformed `raftCapabilities` returns null without dropping the runtime row.
        val newAgentBody =
            """{"context":"new_agent","machineId":"machine-1","options":[""" +
                """{"runtimeId":"opencode","capabilityStatus":"available","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":false,"canSelectInThisContext":true,"runtimeFormV2":{"protocolVersion":2},"raftCapabilities":{"midTurnSteering":true,"subagents":false,"compactionReported":false,"internal":{"turnTokensReported":false,"quotaDetection":"structured"},"source":"machine"}},""" +
                """{"runtimeId":"codex","capabilityStatus":"available","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":false,"canSelectInThisContext":true,"runtimeFormV2":{"protocolVersion":2},"raftCapabilities":{"midTurnSteering":true,"subagents":true,"compactionReported":true,"source":"default"}},""" +
                """{"runtimeId":"grok","capabilityStatus":"available","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":false,"canSelectInThisContext":true,"raftCapabilities":{"midTurnSteering":true,"subagents":true,"compactionReported":false,"source":"probed"}},""" +
                """{"runtimeId":"pi","capabilityStatus":"available","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":false,"canSelectInThisContext":true},""" +
                """{"runtimeId":"cursor","capabilityStatus":"available","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":false,"canSelectInThisContext":true,"raftCapabilities":{"midTurnSteering":"true","subagents":false,"compactionReported":true,"source":"machine"}},""" +
                """{"runtimeId":"qwen","capabilityStatus":"available","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":false,"canSelectInThisContext":true,"raftCapabilities":"unexpected"}""" +
                """]}"""
        val catalog =
            assertIs<DataResult.Content<SharedCreateAgentRuntimeCatalog>>(
                RaftComputersApiClient(RecordingComputersApi(runtimeOptionsBody = newAgentBody))
                    .runtimeOptions(ServerId("server-1"), "machine-1")
            ).data
        val byId = catalog.options.associateBy { it.runtimeId }
        assertEquals(setOf("opencode", "codex", "grok", "pi", "cursor", "qwen"), byId.keys)
        assertEquals(
            ResolvedRuntimeRaftCapabilities(true, false, false, RuntimeCapabilitySource.Machine),
            byId.getValue("opencode").raftCapabilities
        )
        assertEquals(
            ResolvedRuntimeRaftCapabilities(true, true, true, RuntimeCapabilitySource.Default),
            byId.getValue("codex").raftCapabilities
        )
        assertEquals(
            ResolvedRuntimeRaftCapabilities(true, true, false, RuntimeCapabilitySource.Unknown),
            byId.getValue("grok").raftCapabilities
        )
        assertNull(byId.getValue("pi").raftCapabilities)
        assertNull(byId.getValue("cursor").raftCapabilities, "string boolean must be rejected leniently without dropping row")
        assertNull(byId.getValue("qwen").raftCapabilities, "non-object raftCapabilities must not drop row")

        val existingBody =
            """{"context":"existing_agent","machineId":"machine-1","options":[""" +
                """{"runtimeId":"opencode","capabilityStatus":"available","admissionStatus":"available_for_new","admissionReason":null,"current":true,"availableForNew":true,"manageableForCurrentAgent":true,"canSelectInThisContext":true,"runtimeFormV2":{"protocolVersion":2},"raftCapabilities":{"midTurnSteering":true,"subagents":false,"compactionReported":false,"source":"machine"}}""" +
                """]}"""
        val existing =
            assertIs<DataResult.Content<ExistingAgentRuntimeOptions>>(
                RaftComputersApiClient(RecordingComputersApi(agentRuntimeOptionsBody = existingBody))
                    .agentRuntimeOptions(ServerId("server-1"), "agent-1")
            ).data
        assertEquals(
            ResolvedRuntimeRaftCapabilities(true, false, false, RuntimeCapabilitySource.Machine),
            existing.options.single().raftCapabilities
        )
    }

    @Test
    fun machineWorkspacesParsesPartialFlagAndSendsRefreshQueryWhenRequested() = runPortableCoroutineTest {
        val queries = mutableListOf<Pair<String, List<Pair<String, String>>>>()
        val workspacesBody =
            """[{"directoryName":"agent-big","totalSizeBytes":4096,"lastModified":"2026-11-24T00:00:00.000Z","fileCount":200000,"status":"active","agentName":"Big","agentStatus":"active","partial":true},{"directoryName":"agent-small","totalSizeBytes":512,"lastModified":"2026-11-24T00:00:00.000Z","fileCount":3,"status":"active","agentName":"Small","agentStatus":"active"}]"""
        val networkClient =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    queries += path to query
                    return HomeNetworkResponse(code = 200, bodyText = workspacesBody)
                }
            }
        val client = RaftComputersApiClient(RaftComputersNetworkApi(networkClient))

        val cached = assertIs<DataResult.Content<ComputerWorkspacePage>>(client.machineWorkspaces(ServerId("server-1"), "machine-1")).data
        val refreshed = assertIs<DataResult.Content<ComputerWorkspacePage>>(client.machineWorkspaces(ServerId("server-1"), "machine-1", refresh = true)).data

        assertEquals(
            listOf(
                "servers/server-1/machines/machine-1/workspaces" to emptyList(),
                "servers/server-1/machines/machine-1/workspaces" to listOf("refresh" to "1"),
            ),
            queries,
        )
        assertEquals(listOf(true, false), cached.workspaces.map { it.partial })
        assertEquals(listOf(true, false), refreshed.workspaces.map { it.partial })
    }

    @Test
    fun workerRuntimesFieldsPreserveNullVsEmptyAndPutHandlesSuccessAndRefusals() = runPortableCoroutineTest {
        val listBody =
            """
            {"machines":[
              {"id":"m-legacy","name":"Older Server","status":"online","isComputer":true,"runtimes":["claude"]},
              {"id":"m-public","name":"Public Box","status":"online","isComputer":true,"runtimes":["claude","codex"],
               "workerRuntimesTurnedOn":[],"canChangeWorkerRuntimes":true,"workerRuntimesChangeBy":"any_member"},
              {"id":"m-connector","name":"Connector Box","status":"online","isComputer":true,"runtimes":["claude","codex"],
               "workerRuntimesTurnedOn":[],"canChangeWorkerRuntimes":false,"workerRuntimesChangeBy":"connector_or_admin"},
              {"id":"m-unknown","name":"Unknown ChangeBy Box","status":"online","isComputer":true,"runtimes":["claude"],
               "workerRuntimesTurnedOn":[],"canChangeWorkerRuntimes":false,"workerRuntimesChangeBy":"future_mode"},
              {"id":"m-owned","name":"Owned Box","status":"online","isComputer":true,"runtimes":["claude","codex"],
               "workerRuntimesTurnedOn":["codex","pi"],"canChangeWorkerRuntimes":false,"workerRuntimesChangeBy":"owner_or_admin"}
            ]}
            """.trimIndent()
        val listed =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = listBody)).machines(ServerId("server-1"))
            ).data.machines.associateBy { it.id }

        val legacy = listed.getValue("m-legacy").toSettingsComputerSnapshot()
        assertNull(legacy.workerRuntimesTurnedOn, "absent field on older server must stay null")
        assertEquals(false, legacy.canChangeWorkerRuntimes)
        assertNull(legacy.workerRuntimesChangeBy)

        val publicMachine = listed.getValue("m-public").toSettingsComputerSnapshot()
        assertEquals(emptyList(), publicMachine.workerRuntimesTurnedOn)
        assertEquals(true, publicMachine.canChangeWorkerRuntimes)
        assertEquals("any_member", publicMachine.workerRuntimesChangeBy)

        val connectorMachine = listed.getValue("m-connector").toSettingsComputerSnapshot()
        assertEquals(emptyList(), connectorMachine.workerRuntimesTurnedOn)
        assertEquals(false, connectorMachine.canChangeWorkerRuntimes)
        assertEquals("connector_or_admin", connectorMachine.workerRuntimesChangeBy)

        val unknownChangeByMachine = listed.getValue("m-unknown").toSettingsComputerSnapshot()
        assertNull(unknownChangeByMachine.workerRuntimesChangeBy)

        val ownedMachine = listed.getValue("m-owned").toSettingsComputerSnapshot()
        assertEquals(listOf("codex", "pi"), ownedMachine.workerRuntimesTurnedOn)
        assertEquals(false, ownedMachine.canChangeWorkerRuntimes)
        assertEquals("owner_or_admin", ownedMachine.workerRuntimesChangeBy)

        // PUT /servers/:id/machines/:machineId/worker-runtimes success + refusals.
        val captured = mutableListOf<Triple<String, String, String?>>()
        var nextResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"machine":{"id":"m-public","name":"Public Box","status":"online","isComputer":true,"runtimes":["claude","codex"],"workerRuntimesTurnedOn":["codex","pi"],"canChangeWorkerRuntimes":true,"workerRuntimesChangeBy":"connector_or_admin"}}"""
            )
        val networkClient =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    captured += Triple(method, path, bodyText)
                    return nextResponse
                }
            }
        val client = RaftComputersApiClient(RaftComputersNetworkApi(networkClient))

        val saved =
            assertIs<DataResult.Content<ComputerWorkerRuntimesChange>>(
                client.setMachineWorkerRuntimes(ServerId("server-1"), "m-public", listOf("codex", "pi", "codex"))
            ).data
        assertEquals(
            Triple("PUT", "servers/server-1/machines/m-public/worker-runtimes", """{"runtimes":["codex","pi"]}"""),
            captured.single()
        )
        assertEquals(listOf("codex", "pi"), saved.machine?.workerRuntimesTurnedOn)
        assertEquals("connector_or_admin", saved.machine?.workerRuntimesChangeBy)

        val forbiddenTraceId = "abcdef0123456789abcdef0123456789"
        nextResponse =
            HomeNetworkResponse(
                code = 403,
                bodyText =
                    """{"code":"worker_runtimes_forbidden","error":"Only @alice, this Computer's owner, or an owner or admin of this server can change which runtimes Workers may use on it."}""",
                responseHeaders = mapOf("X-Trace-Id" to listOf(forbiddenTraceId)),
            )
        val forbidden =
            assertIs<DataResult.NoPermission>(
                client.setMachineWorkerRuntimes(ServerId("server-1"), "m-public", listOf("codex"))
            )
        assertEquals("worker_runtimes_forbidden", forbidden.blocker.code)
        assertEquals("worker_runtimes_forbidden", forbidden.blocker.serverCode)
        assertEquals(
            "Only @alice, this Computer's owner, or an owner or admin of this server can change which runtimes Workers may use on it.",
            forbidden.blocker.serverMessage
        )
        assertEquals(forbiddenTraceId, forbidden.blocker.traceId)

        nextResponse =
            HomeNetworkResponse(
                code = 400,
                bodyText = """{"code":"worker_runtimes_invalid","error":"Send runtimes as a list of runtime ids."}""",
            )
        val invalid =
            assertIs<DataResult.Error>(
                client.setMachineWorkerRuntimes(ServerId("server-1"), "m-public", listOf("bogus"))
            )
        assertEquals("worker_runtimes_invalid", invalid.error.code)
        assertEquals(false, invalid.error.retryable)
        assertEquals("Send runtimes as a list of runtime ids.", invalid.error.serverMessage)

        nextResponse =
            HomeNetworkResponse(
                code = 404,
                bodyText = """{"code":"machine_not_found","error":"That Computer is not in this server."}""",
            )
        val notFound =
            assertIs<DataResult.Error>(
                client.setMachineWorkerRuntimes(ServerId("server-1"), "m-missing", emptyList())
            )
        assertEquals("machine_not_found", notFound.error.code)
        assertEquals(false, notFound.error.retryable)

        nextResponse =
            HomeNetworkResponse(
                code = 500,
                bodyText = """{"error":"Failed to change the runtimes Workers may use on this Computer"}""",
            )
        val serverFailure =
            assertIs<DataResult.Error>(
                client.setMachineWorkerRuntimes(ServerId("server-1"), "m-public", listOf("codex"))
            )
        assertEquals("server_unavailable", serverFailure.error.code)
        assertEquals(true, serverFailure.error.retryable)
        assertNull(serverFailure.error.serverMessage)
    }

    @Test
    fun allowedUserIdsPreservesNullVsEmptyListVsPopulatedListAcrossListSyncAndSettingsParser() = runPortableCoroutineTest {
        val listBody =
            """
            {"machines":[
              {"id":"m-open","name":"Open Box","status":"online","isComputer":true,"runtimes":["claude"]},
              {"id":"m-empty-list","name":"Empty List Box","status":"online","isComputer":true,"runtimes":["claude"],"allowedUserIds":[]},
              {"id":"m-listed","name":"Listed Box","status":"online","isComputer":true,"runtimes":["claude"],"allowedUserIds":["u-1"," u-2 ","u-1",""]}
            ]}
            """.trimIndent()
        val listed =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = listBody)).machines(ServerId("server-1"))
            ).data.machines.associateBy { it.id }

        val open = listed.getValue("m-open").toSettingsComputerSnapshot()
        assertNull(open.allowedUserIds)
        assertEquals(false, open.hasAllowedUsersList)

        val emptyListMachine = listed.getValue("m-empty-list").toSettingsComputerSnapshot()
        assertEquals(emptyList(), emptyListMachine.allowedUserIds)
        assertEquals(true, emptyListMachine.hasAllowedUsersList)

        val listedMachine = listed.getValue("m-listed").toSettingsComputerSnapshot()
        assertEquals(listOf("u-1", "u-2"), listedMachine.allowedUserIds)
        assertEquals(true, listedMachine.hasAllowedUsersList)

        // Incremental sync rows preserve absent vs empty array vs populated list.
        val syncOpen =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"m-open","name":"Open Box","status":"online","isComputer":true}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertNull(syncOpen.allowedUserIds)

        val syncEmpty =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"m-empty-list","name":"Empty List Box","status":"online","isComputer":true,"allowedUserIds":[]}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertEquals(emptyList(), syncEmpty.allowedUserIds)

        val syncPopulated =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"m-listed","name":"Listed Box","status":"online","isComputer":true,"allowedUserIds":["u-1"]}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertEquals(listOf("u-1"), syncPopulated.allowedUserIds)

        // Fallback SettingsParser preserves the same null vs empty vs populated distinction.
        val settingsParsed = requireNotNull(parseSharedSettingsComputers(listBody)).computers.associateBy { it.id }
        assertEquals(false, settingsParsed.getValue("m-open").hasAllowedUsersList)
        assertEquals(emptyList(), settingsParsed.getValue("m-empty-list").allowedUserIds)
        assertEquals(true, settingsParsed.getValue("m-empty-list").hasAllowedUsersList)
        assertEquals(listOf("u-1", "u-2"), settingsParsed.getValue("m-listed").allowedUserIds)
    }

    @Test
    fun voiceWorkerFieldDecodesLiveValueAndDefaultsFalseWhenAbsentOrNull() = runPortableCoroutineTest {
        val listBody =
            """
            {"machines":[
              {"id":"m-legacy","name":"Older Server","status":"online","isComputer":true,"runtimes":["claude","codex"]},
              {"id":"m-null","name":"Null Field","status":"online","isComputer":true,"runtimes":["codex"],"voiceWorker":null},
              {"id":"m-off","name":"Voice Worker Off","status":"online","isComputer":true,"runtimes":["codex"],"voiceWorker":false},
              {"id":"m-on","name":"Voice Worker On","status":"online","isComputer":true,"runtimes":["codex"],"voiceWorker":true}
            ]}
            """.trimIndent()
        val listed =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = listBody)).machines(ServerId("server-1"))
            ).data.machines.associateBy { it.id }

        assertEquals(false, listed.getValue("m-legacy").voiceWorker)
        assertEquals(false, listed.getValue("m-legacy").toSettingsComputerSnapshot().voiceWorker)
        assertEquals(false, listed.getValue("m-null").voiceWorker)
        assertEquals(false, listed.getValue("m-off").voiceWorker)
        assertEquals(true, listed.getValue("m-on").voiceWorker)
        assertEquals(true, listed.getValue("m-on").toSettingsComputerSnapshot().voiceWorker)

        val syncOn =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"m-sync-on","name":"Sync On","status":"online","runtimes":["codex"],"voiceWorker":true}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        val syncOff =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"m-sync-off","name":"Sync Off","status":"online","runtimes":["codex"],"voiceWorker":false}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        val syncAbsent =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"m-sync-absent","name":"Sync Absent","status":"online","runtimes":["codex"]}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertEquals(true, syncOn.voiceWorker)
        assertEquals(false, syncOff.voiceWorker)
        assertEquals(false, syncAbsent.voiceWorker)
    }

    /**
     * Codex Realtime voice calls (slock 32f0adc04 `routes/servers.ts` buildMachineList: `voiceWorker: false`,
     * `codexRealtimeVoice: codexRealtimeOn && online && codexRealtimeCapable`): only an explicit `true` offers calls.
     */
    @Test
    fun codexRealtimeVoiceFieldDecodesLiveValueAndDefaultsFalse() = runPortableCoroutineTest {
        val listBody =
            """
            {"machines":[
              {"id":"m-legacy","name":"Older Server","status":"online","isComputer":true,"runtimes":["codex"]},
              {"id":"m-off","name":"Flag Off","status":"online","isComputer":true,"runtimes":["codex"],"voiceWorker":false,"codexRealtimeVoice":false},
              {"id":"m-on","name":"Codex Voice","status":"online","isComputer":true,"runtimes":["codex"],"voiceWorker":false,"codexRealtimeVoice":true}
            ]}
            """.trimIndent()
        val listed =
            assertIs<DataResult.Content<ComputerListSummary>>(
                RaftComputersApiClient(RecordingComputersApi(machinesBody = listBody)).machines(ServerId("server-1"))
            ).data.machines.associateBy { it.id }

        assertEquals(false, listed.getValue("m-legacy").codexRealtimeVoice)
        assertEquals(false, listed.getValue("m-off").codexRealtimeVoice)
        assertEquals(true, listed.getValue("m-on").codexRealtimeVoice)
        assertEquals(true, listed.getValue("m-on").toSettingsComputerSnapshot().codexRealtimeVoice)

        val syncOn =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"m-sync-on","name":"Sync On","status":"online","runtimes":["codex"],"codexRealtimeVoice":true}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertEquals(true, syncOn.codexRealtimeVoice)
    }

    @Test
    fun machinesListParsesSuggestedRuntimeVersionsAndDropsMalformedRowsOrPayloadWithoutFailing() = runPortableCoroutineTest {
        val validApi =
            RecordingComputersApi(
                machinesBody =
                    """{
                        "machines":[],
                        "latestDaemonVersion":null,
                        "latestComputerVersion":null,
                        "suggestedRuntimeVersions":{
                            "schemaVersion":1.0,
                            "updatedAt":"2026-12-12",
                            "runtimes":{
                                "codex":{"version":"0.180.0","reason":"Supports GPT-6.4","evidence":"https://example.com"},
                                " codex ":{"version":"not-semver","reason":"Malformed sibling must not clobber valid codex"},
                                "badVer":{"version":"not-semver","reason":"Dropped"},
                                "badReason":{"version":"1.2.3","reason":"   "},
                                "nonStringReason":{"version":"1.2.3","reason":42},
                                "":{"version":"1.2.3","reason":"Blank key"}
                            }
                        }
                    }"""
            )
        val validResult = RaftComputersApiClient(validApi).machines(ServerId("server-1"))
        val validList = assertIs<DataResult.Content<ComputerListSummary>>(validResult).data
        assertEquals(
            SuggestedRuntimeVersionsManifest(
                schemaVersion = 1,
                updatedAt = "2026-12-12",
                runtimes = mapOf("codex" to SuggestedRuntimeVersionEntry(version = "0.180.0", reason = "Supports GPT-6.4")),
            ),
            validList.suggestedRuntimeVersions,
        )

        // Absent or explicit null suggestedRuntimeVersions yields null cleanly.
        val nullApi =
            RecordingComputersApi(
                machinesBody = """{"machines":[],"suggestedRuntimeVersions":null}"""
            )
        assertNull(assertIs<DataResult.Content<ComputerListSummary>>(RaftComputersApiClient(nullApi).machines(ServerId("server-1"))).data.suggestedRuntimeVersions)

        val omittedApi = RecordingComputersApi(machinesBody = """{"machines":[]}""")
        assertNull(assertIs<DataResult.Content<ComputerListSummary>>(RaftComputersApiClient(omittedApi).machines(ServerId("server-1"))).data.suggestedRuntimeVersions)

        // Malformed top-level suggestedRuntimeVersions must be dropped to null without failing the machines list load.
        for (badField in listOf(
            """"not a manifest"""",
            """{"schemaVersion":99,"updatedAt":"2026-12-12","runtimes":{}}""",
            """{"schemaVersion":1.5,"updatedAt":"2026-12-12","runtimes":{}}""",
            """{"schemaVersion":"1","updatedAt":"2026-12-12","runtimes":{}}""",
            """{"schemaVersion":true,"updatedAt":"2026-12-12","runtimes":{}}""",
            """{"schemaVersion":null,"updatedAt":"2026-12-12","runtimes":{}}""",
            """{"schemaVersion":1,"updatedAt":"","runtimes":{}}""",
            """{"schemaVersion":1,"updatedAt":null,"runtimes":{}}""",
            """{"schemaVersion":1,"updatedAt":123,"runtimes":{}}""",
            """{"schemaVersion":1,"updatedAt":"2026-12-12","runtimes":[]}""",
            """{"schemaVersion":1,"updatedAt":"2026-12-12","runtimes":null}""",
            """{"schemaVersion":1,"updatedAt":"2026-12-12","runtimes":"bad"}""",
        )) {
            val badApi =
                RecordingComputersApi(
                    machinesBody = """{"machines":[],"suggestedRuntimeVersions":$badField}"""
                )
            val result = RaftComputersApiClient(badApi).machines(ServerId("server-1"))
            val content = assertIs<DataResult.Content<ComputerListSummary>>(result)
            assertNull(content.data.suggestedRuntimeVersions, "Expected null for malformed suggestedRuntimeVersions=$badField")
        }
    }

    @Test
    fun machinesListParsesOptionalCloudStateAdditively() = runPortableCoroutineTest {
        val body =
            """
            {
              "machines": [
                {"id": "cloud-asleep", "name": "Cloud 1", "status": "offline", "isComputer": true, "cloudState": "asleep"},
                {"id": "cloud-waking", "name": "Cloud 2", "status": "offline", "isComputer": true, "cloudState": " waking "},
                {"id": "cloud-error", "name": "Cloud 3", "status": "offline", "isComputer": true, "cloudState": "error"},
                {"id": "cloud-future", "name": "Cloud 4", "status": "offline", "isComputer": true, "cloudState": "suspending"},
                {"id": "cloud-blank", "name": "Cloud 5", "status": "offline", "isComputer": true, "cloudState": "   "},
                {"id": "ordinary", "name": "Laptop", "status": "offline", "isComputer": true}
              ]
            }
            """.trimIndent()
        val result = assertIs<DataResult.Content<ComputerListSummary>>(
            RaftComputersApiClient(RecordingComputersApi(machinesBody = body)).machines(ServerId("server-1"))
        ).data
        val byId = result.machines.associateBy { it.id }
        assertEquals("asleep", byId.getValue("cloud-asleep").cloudState)
        assertEquals("waking", byId.getValue("cloud-waking").cloudState)
        assertEquals("error", byId.getValue("cloud-error").cloudState)
        assertEquals("suspending", byId.getValue("cloud-future").cloudState)
        assertNull(byId.getValue("cloud-blank").cloudState)
        assertNull(byId.getValue("ordinary").cloudState)
    }

    // Shared with ComputerControllerPermissionsTest.
    internal class RecordingComputersApi(
        private val machinesBody: String =
            """{"machines":[{"id":"machine-1","name":"Maria Laptop","status":"online","statusVersion":7,"apiKeyPrefix":"sk_machine_abc","runtimes":["claude","codex"],"daemonVersion":"0.53.0","computerVersion":"0.0.61","isComputer":true,"hostname":"maria.local","os":"darwin","description":"Runs production agents","lastHeartbeat":"2026-06-14T02:00:00.000Z","createdAt":"2026-05-01T00:00:00.000Z"}],"latestDaemonVersion":"0.53.0","latestComputerVersion":"0.0.62"}""",
        private val registerBody: String =
            """{"machine":{"id":"machine-1","name":"Maria","status":"offline","statusVersion":0,"apiKeyPrefix":"sk_machine_123456","runtimes":[],"daemonVersion":null,"hostname":null,"os":null,"lastHeartbeat":null,"createdAt":null},"apiKey":"sk_machine_123456"}""",
        private val renameBody: String =
            """{"id":"machine-1","name":"Maria Laptop","status":"online","statusVersion":7,"apiKeyPrefix":"sk_machine_abc","runtimes":["claude","codex"],"daemonVersion":"0.53.0","hostname":"maria.local","os":"darwin","description":"Build host","lastHeartbeat":"2026-06-14T02:00:00.000Z","createdAt":"2026-05-01T00:00:00.000Z"}""",
        private val commandBody: String = """{"ok":true}""",
        private val rotateBody: String = """{"apiKey":"sk_machine_123456"}""",
        private val workspacesBody: String =
            """[{"directoryName":"agent-live","totalSizeBytes":2048,"lastModified":"2026-05-26T00:00:00.000Z","fileCount":12,"status":"active","agentName":"Noel","agentStatus":"active"},{"directoryName":"agent-old","totalSizeBytes":1,"lastModified":"2026-05-25T00:00:00.000Z","fileCount":1,"status":"orphan","agentName":null,"agentStatus":null}]""",
        private val runtimeModelsBody: String =
            """{"models":[{"id":"sonnet","label":"Claude Sonnet","verified":"launchable","supportedReasoningEfforts":["low","medium","high","xhigh"],"defaultReasoningEffort":"medium"},{"id":"opus","label":"Claude Opus"}],"default":"sonnet"}""",
        private val runtimeOptionsBody: String = canonicalRuntimeOptionsBody,
        private val agentRuntimeOptionsBody: String = canonicalAgentRuntimeOptionsBody
    ) : RaftComputersApi {
        var respond: ((Int) -> HomeNetworkResponse)? = null
        val calls = mutableListOf<String>()

        override suspend fun machines(serverId: ServerId): HomeNetworkResponse {
            calls += "GET servers/${serverId.value}/machines"
            return respond?.invoke(403) ?: ok(machinesBody)
        }

        override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse {
            calls += "POST servers/${serverId.value}/machines body=$body"
            return respond?.invoke(403) ?: ok(registerBody)
        }

        override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse {
            calls += "PATCH servers/${serverId.value}/machines/$machineId body=$body"
            return respond?.invoke(400) ?: ok(renameBody)
        }

        override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse {
            calls += "DELETE servers/${serverId.value}/machines/$machineId"
            return respond?.invoke(409) ?: ok(commandBody)
        }

        override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse {
            calls += "POST servers/${serverId.value}/machines/$machineId/rotate-key"
            return respond?.invoke(403) ?: ok(rotateBody)
        }

        override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse {
            calls += "GET servers/${serverId.value}/machines/$machineId/workspaces"
            return respond?.invoke(307) ?: ok(workspacesBody)
        }

        override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse {
            calls += "GET servers/${serverId.value}/machines/$machineId/runtime-models/$runtime"
            return respond?.invoke(503) ?: ok(runtimeModelsBody)
        }

        override suspend fun runtimeOptions(serverId: ServerId, machineId: String): HomeNetworkResponse {
            calls += "GET servers/${serverId.value}/machines/$machineId/runtime-options"
            return ok(runtimeOptionsBody)
        }

        override suspend fun agentRuntimeOptions(serverId: ServerId, agentId: String): HomeNetworkResponse {
            calls += "GET agents/$agentId/runtime-options"
            return ok(agentRuntimeOptionsBody)
        }

        override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse {
            calls += "DELETE servers/${serverId.value}/machines/$machineId/workspaces/$directoryName"
            return ok(commandBody)
        }

        private fun ok(body: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = body)
    }

    private companion object {
        /** slock agents.ts `GET /agents/:id/runtime-options` rows as runtimeAdmissionService projects them at d759141c94. */
        val canonicalAgentRuntimeOptionsBody =
            """{"context":"existing_agent","machineId":"machine-1","options":[""" +
                """{"runtimeId":"claude","capabilityStatus":"available","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":false,"canSelectInThisContext":true,"runtimeFormV2":{"protocolVersion":2}},""" +
                """{"runtimeId":"antigravity","capabilityStatus":"available","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":false,"canSelectInThisContext":true,"runtimeFormV2":{"protocolVersion":2}},""" +
                """{"runtimeId":"copilot","capabilityStatus":"available","admissionStatus":"grandfathered_current","admissionReason":"deprecated","current":true,"availableForNew":false,"manageableForCurrentAgent":true,"canSelectInThisContext":true,"runtimeFormV2":{"protocolVersion":2}}""" +
                """]}"""

        val canonicalRuntimeOptionsBody =
            """{"context":"new_agent","machineId":"machine-1","options":[{"runtimeId":"codex","capabilityStatus":"available","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":true,"canSelectInThisContext":true},{"runtimeId":"builtin","capabilityStatus":"available","admissionStatus":"available_for_new","admissionReason":null,"current":false,"availableForNew":true,"manageableForCurrentAgent":true,"canSelectInThisContext":true,"runtimeFormV2":{"protocolVersion":2}}]}"""

    }
}
