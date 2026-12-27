package build.raft.app.data

import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskAfterRef
import build.raft.app.model.TaskCreated
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.TaskUpdated
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMutationResult
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Contract and unit tests for task dependencies (`#wg-mobile-sync:#615`, botiverse/slock `#19962` /
 * `#19969` / `#20017`): feature flag registration & diagnostics overrides, `POST /tasks/:id/after`
 * requests/responses/refusals, 409 refresh, wire & realtime parsing, defensive deletion cleanup,
 * live status derivation, cycle filtering, history events, and `task-after` notices.
 */
class TaskDependenciesContractTest {
    private val server = ServerId("server-1")
    private val channel = ChannelId("channel-1")

    private fun jsonObj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun sampleTask(
        id: String,
        number: Int,
        title: String = "Task $number",
        status: TaskStatus = TaskStatus.Todo,
        channelId: ChannelId = channel,
        revision: Long? = 4L,
        after: List<TaskAfterRef> = emptyList(),
        before: List<TaskAfterRef>? = null,
        beforeCount: Int? = null,
        isLegacy: Boolean = false,
        readOnlyReason: String? = null,
    ): TaskSummary =
        TaskSummary(
            id = TaskId(id),
            title = title,
            status = status,
            taskNumber = number,
            channelId = channelId,
            updatedAtLabel = "2026-12-24T18:00:00Z",
            revision = revision,
            after = after,
            before = before,
            beforeCount = beforeCount,
            afterReported = after.isNotEmpty(),
            beforeReported = before != null,
            isLegacy = isLegacy,
            readOnlyReason = readOnlyReason,
        )

    @Test
    fun featureFlagDefaultsOffAndSupportsClientConfigEvaluateAndDiagnosticsOverride() = runTest {
        assertEquals("task_dependencies_write", TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY)
        assertTrue(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertTrue(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CENTRAL_DIAGNOSTIC_OVERRIDE_KEYS)

        val clientConfigApi =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    error("evaluate should not run when client-config succeeds")

                override suspend fun fetchClientConfig(
                    serverId: ServerId?,
                    ifNoneMatch: String?,
                ): HomeNetworkResponse =
                    HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """{"schemaVersion":1,"configVersion":2001,"platform":"mobile","serverId":"${server.value}","flags":{"$TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY":true},"variants":{},"traceSample":{}}""",
                    )
            }
        val viaClientConfig = SharedServerFeatureFlags(clientConfigApi)
        assertFalse(viaClientConfig.isTaskDependenciesWriteEnabled(null))
        assertFalse(viaClientConfig.isTaskDependenciesWriteEnabled(server))
        viaClientConfig.prefetch(server)
        assertTrue(viaClientConfig.isTaskDependenciesWriteEnabled(server))
        assertFalse(viaClientConfig.isTaskDependenciesWriteEnabled(ServerId("server-other")))

        val evaluateApi =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    HomeNetworkResponse(
                        code = 200,
                        bodyText = """{"evaluations":[{"key":"$TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY","enabled":true,"reason":"default"}]}""",
                    )
            }
        val viaEvaluate = SharedServerFeatureFlags(evaluateApi)
        viaEvaluate.prefetch(server)
        assertTrue(viaEvaluate.isTaskDependenciesWriteEnabled(server))

        var now = 1_000L
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { now },
                readStateController = ReadStateV1DiagnosticOverrideController { now },
            )
        val scope = DiagnosticFeatureFlagScope("https://api.example", "acct-1", server.value)
        assertTrue(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY in registry.supportedKeys)
        registry.configureEntitlement(true)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        assertTrue(registry.decide(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY, false, scope).finalEffective)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertFalse(registry.decide(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY, true, scope).finalEffective)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server),
        )
        assertTrue(registry.decide(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY, true, scope).finalEffective)
    }

    @Test
    fun requestBodyOmitsEmptyListsAndNullRevision() {
        val addOnly = jsonObj(buildSharedTaskAfterBody(add = listOf(65), expectedRevision = 7L))
        assertEquals(setOf("add", "expectedRevision"), addOnly.keys)
        assertEquals(listOf(65), addOnly["add"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(7L, addOnly["expectedRevision"]!!.jsonPrimitive.long)

        val removeOnly = jsonObj(buildSharedTaskAfterBody(remove = listOf(65, 64), expectedRevision = null))
        assertEquals(setOf("remove"), removeOnly.keys)
        assertEquals(listOf(65, 64), removeOnly["remove"]!!.jsonArray.map { it.jsonPrimitive.int })
    }

    @Test
    fun responseParsingHandlesSavedConflictsAndRefusals() {
        val traceId = "0123456789abcdef0123456789abcdef"
        val savedBody =
            """{"task":{"id":"task-66","channelId":"channel-1","taskNumber":66,"title":"Ship web","status":"todo","revision":5,"after":[{"taskNumber":65,"title":"Schema","status":"in_progress","claimedByName":"archer"}],"before":[{"taskNumber":67,"title":"QA","status":"todo","claimedByName":null}],"beforeCount":1}}"""
        val saved =
            assertIs<TaskAfterUpdateResult.Saved>(
                HomeNetworkResponse(code = 200, bodyText = savedBody).toTaskAfterUpdateResult(TaskId("task-66")),
            )
        assertEquals(5L, saved.task.revision)
        assertTrue(saved.task.afterReported)
        assertTrue(saved.task.beforeReported)
        assertEquals(1, saved.task.after.size)
        assertEquals(65, saved.task.after[0].taskNumber)
        assertEquals(TaskStatus.InProgress, saved.task.after[0].status)
        assertEquals("archer", saved.task.after[0].claimedByName)
        assertEquals(listOf(67), saved.task.before?.map { it.taskNumber })
        assertEquals(1, saved.task.beforeCount)

        val wrongId =
            assertIs<TaskAfterUpdateResult.Failed>(
                HomeNetworkResponse(code = 200, bodyText = savedBody).toTaskAfterUpdateResult(TaskId("task-999")),
            )
        assertEquals("tasks_after_contract_mismatch", wrongId.error.code)

        val cycle =
            assertIs<TaskAfterUpdateResult.Conflict>(
                HomeNetworkResponse(
                    code = 409,
                    bodyText = null,
                    errorBodyText = """{"error":"#65 already starts after #66, so #66 can't start after #65.","code":"task_after_cycle"}""",
                    responseHeaders = mapOf("X-Trace-Id" to listOf(traceId)),
                ).toTaskAfterUpdateResult(TaskId("task-66")),
            )
        assertEquals(TaskAfterRefusalCodes.CYCLE, cycle.error.serverCode)
        assertEquals(traceId, cycle.error.traceId)
        assertNull(cycle.currentRevision)

        val stale =
            assertIs<TaskAfterUpdateResult.Conflict>(
                HomeNetworkResponse(
                    code = 409,
                    bodyText = null,
                    errorBodyText = """{"error":"task state changed concurrently","code":"task_revision_conflict","currentRevision":9}""",
                    responseHeaders = mapOf("X-Trace-Id" to listOf(traceId)),
                ).toTaskAfterUpdateResult(TaskId("task-66")),
            )
        assertEquals(9L, stale.currentRevision)

        val flagOff =
            assertIs<TaskAfterUpdateResult.Failed>(
                HomeNetworkResponse(
                    code = 404,
                    bodyText = null,
                    errorBodyText = """{"error":"This server has no task dependencies yet: nothing was written.","code":"unsupported_capability"}""",
                    responseHeaders = mapOf("X-Trace-Id" to listOf(traceId)),
                ).toTaskAfterUpdateResult(TaskId("task-66")),
            )
        assertEquals(TaskAfterRefusalCodes.UNSUPPORTED_CAPABILITY, flagOff.error.serverCode)
        assertEquals("tasks_after_404", flagOff.error.code)
        assertFalse(flagOff.error.retryable)

        val selfRefusal =
            assertIs<TaskAfterUpdateResult.Failed>(
                HomeNetworkResponse(
                    code = 400,
                    bodyText = null,
                    errorBodyText = """{"error":"#66 can't start after itself: nothing changed.","code":"task_after_self"}""",
                ).toTaskAfterUpdateResult(TaskId("task-66")),
            )
        assertEquals(TaskAfterRefusalCodes.SELF, selfRefusal.error.serverCode)
    }

    @Test
    fun wireAndRealtimeParsersDecodeAfterBeforeAndBeforeCount() {
        val listJson =
            """{"tasks":[{"id":"task-66","channelId":"channel-1","taskNumber":66,"title":"Ship web","status":"todo","revision":3,"after":[{"taskNumber":65,"title":"Schema","status":"todo","claimedByName":"alice"},{"taskNumber":0,"title":"Invalid","status":"todo"}],"beforeCount":2}]}"""
        val parsedList = assertNotNull(parseSharedServerTasksPayload(listJson))
        val row = parsedList.tasks.single()
        assertTrue(row.afterReported)
        assertFalse(row.beforeReported)
        assertEquals(1, row.after.size)
        assertEquals(65, row.after.single().taskNumber)
        assertEquals(2, row.beforeCount)

        val mapper = RealtimeEventMapper(diagnosticsLogger = {})
        val createdFrame =
            """{"channelId":"channel-1","tasks":[{"id":"task-66","channelId":"channel-1","taskNumber":66,"title":"Ship web","status":"todo","revision":1,"after":[{"taskNumber":65,"title":"Schema","status":"in_progress"}],"beforeCount":0}]}"""
        val created = assertIs<TaskCreated>(mapper.map("task:created", createdFrame))
        assertEquals(listOf(65), created.tasks.single().after.map { it.taskNumber })
        assertEquals(0, created.tasks.single().beforeCount)

        val updatedFrame =
            """{"channelId":"channel-1","task":{"id":"task-66","channelId":"channel-1","taskNumber":66,"title":"Ship web","status":"todo","revision":2,"after":[{"taskNumber":65,"title":"Schema","status":"done"}],"before":[{"taskNumber":67,"title":"Verify","status":"todo"}],"beforeCount":1}}"""
        val updated = assertIs<TaskUpdated>(mapper.map("task:updated", updatedFrame))
        assertEquals(TaskStatus.Done, updated.task.after.single().status)
        assertEquals(listOf(67), updated.task.before?.map { it.taskNumber })
        assertEquals(1, updated.task.beforeCount)
    }

    @Test
    fun openAfterLiveStatusHoldingCandidatesComesBeforeAndDeleteCleanup() {
        val t64 = sampleTask("t64", 64, "Closed task", status = TaskStatus.Closed)
        val t65 = sampleTask("t65", 65, "Schema", status = TaskStatus.InProgress)
        val t66 =
            sampleTask(
                "t66",
                66,
                "Web",
                status = TaskStatus.Todo,
                after = listOf(TaskAfterRef(65, "Schema", TaskStatus.Todo)),
            )
        val t67 =
            sampleTask(
                "t67",
                67,
                "Mobile",
                status = TaskStatus.Todo,
                after = listOf(TaskAfterRef(66, "Web", TaskStatus.Todo)),
            )
        val t68 = sampleTask("t68", 68, "Independent", status = TaskStatus.Todo)
        val otherChannel = sampleTask("t99", 99, "Other board", channelId = ChannelId("channel-2"))
        val board = listOf(t64, t65, t66, t67, t68, otherChannel)

        assertEquals(listOf(65), openTaskAfterNumbers(t66, board))
        assertEquals(listOf(65), taskAfterHoldingStart(t66, board))
        assertEquals(emptyList(), taskAfterHoldingStart(t66.copy(status = TaskStatus.InProgress), board))

        // Live board status Done clears hold even when snapshot ref still says Todo.
        val doneBoard = board.map { if (it.taskNumber == 65) it.copy(status = TaskStatus.Done) else it }
        assertEquals(emptyList(), openTaskAfterNumbers(t66, doneBoard))

        // Candidates for t66 exclude self (66), existing after (65), Closed (64),
        // transitive dependent (67 -> 66), and other channel (99); only 68 remains.
        assertEquals(listOf(68), taskAfterCandidates(t66, board).mapNotNull { it.taskNumber })

        // At TASK_AFTER_MAX, no candidates are offered.
        val maxedAfter = (1..TASK_AFTER_MAX).map { TaskAfterRef(it, "Pre $it", TaskStatus.Todo) }
        assertEquals(emptyList(), taskAfterCandidates(t68.copy(after = maxedAfter), board))

        // Comes before derives live from board when loaded, else falls back to task.before.
        assertEquals(listOf(66), tasksComingAfter(t65, board).map { it.taskNumber })
        val withSnapshotBefore = t65.copy(before = listOf(TaskAfterRef(70, "Cached", TaskStatus.Todo)))
        assertEquals(listOf(70), tasksComingAfter(withSnapshotBefore, null).map { it.taskNumber })

        // Deleting t65 defensively strips 65 from t66.after and decrements t65's prereqs' beforeCount.
        val t66AfterDelete = t66.withoutRemovedTaskDependency(t65)
        assertTrue(t66AfterDelete.after.isEmpty())
        val t65WithCount = t65.copy(before = null, beforeCount = 1)
        assertEquals(0, t65WithCount.withoutRemovedTaskDependency(t66).beforeCount)

        // Edit permission gate matches amend.
        assertTrue(t66.canEditTaskAfter(canWriteChannel = true))
        assertFalse(t66.canEditTaskAfter(canWriteChannel = false))
        assertFalse(t66.copy(isLegacy = true).canEditTaskAfter(canWriteChannel = true))
        assertFalse(t66.copy(readOnlyReason = "historical_joint_task").canEditTaskAfter(canWriteChannel = true))
    }

    @Test
    fun storeUpdateTaskAfterFoldsSavedRefreshesOn409AndCleansUpOnDelete() = runTest {
        val authStore =
            InMemoryRaftAuthSessionStore(
                StoredAuthSession(
                    user = StoredAuthUser(id = "user-1", email = "user@raft.build"),
                    accessToken = "token",
                    refreshToken = "refresh",
                    selectedServerId = server.value,
                )
            )
        val t65 = sampleTask("task-65", 65, "Schema", status = TaskStatus.Todo, revision = 2L)
        val t66 = sampleTask("task-66", 66, "Web", status = TaskStatus.Todo, revision = 4L)
        val traceId = "abcdef0123456789abcdef0123456789"
        var afterResponse: () -> HomeNetworkResponse = {
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"task":{"id":"task-66","channelId":"channel-1","taskNumber":66,"title":"Web","status":"todo","revision":5,"after":[{"taskNumber":65,"title":"Schema","status":"todo"}],"before":[],"beforeCount":0}}""",
            )
        }
        var refreshedReads = 0
        val api =
            object : RaftTasksApi {
                override suspend fun serverTasks(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
                    HomeNetworkResponse(code = 501, bodyText = null)

                override suspend fun updateTaskStatus(taskId: TaskId, status: TaskStatus): HomeNetworkResponse =
                    HomeNetworkResponse(code = 501, bodyText = null)

                override suspend fun updateTaskAfter(serverId: ServerId, taskId: TaskId, bodyText: String): HomeNetworkResponse =
                    afterResponse()

                override suspend fun taskByNumber(
                    serverId: ServerId,
                    channelId: ChannelId,
                    taskNumber: Int,
                    priority: DataRequestPriority,
                ): HomeNetworkResponse {
                    refreshedReads += 1
                    return HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """{"task":{"id":"task-66","channelId":"channel-1","taskNumber":66,"title":"Web refreshed","status":"todo","revision":6,"after":[{"taskNumber":65,"title":"Schema","status":"todo"}],"before":[],"beforeCount":0}}""",
                    )
                }

                override suspend fun deleteTask(serverId: ServerId, taskId: TaskId): HomeNetworkResponse =
                    HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
            }
        val viewModel =
            SharedTasksViewModel(
                authStore = authStore,
                dataSource = SharedTasksDataSource(api),
                scope = SharedTasksScope.Channel(channel),
                runtimeScopeOverride = backgroundScope,
            )
        viewModel.dispatch(
            SharedTasksRouteIntent.SeedContent(
                TaskSnapshot(tasks = listOf(t65, t66), summaryCounts = mapOf(TaskStatus.Todo to 2))
            )
        )

        val saved = assertIs<TaskAfterUpdateResult.Saved>(viewModel.updateTaskAfter(t66, add = listOf(65)))
        assertEquals(listOf(65), saved.task.after.map { it.taskNumber })
        assertEquals(listOf(65), viewModel.state.value.currentTaskSummary("task-66")?.after?.map { it.taskNumber })

        // 409 triggers re-read of the task before returning Conflict.
        afterResponse = {
            HomeNetworkResponse(
                code = 409,
                bodyText = null,
                errorBodyText = """{"error":"#65 already starts after #66","code":"task_after_cycle"}""",
                responseHeaders = mapOf("X-Trace-Id" to listOf(traceId)),
            )
        }
        val conflict = assertIs<TaskAfterUpdateResult.Conflict>(viewModel.updateTaskAfter(saved.task, add = listOf(64)))
        assertEquals(TaskAfterRefusalCodes.CYCLE, conflict.error.serverCode)
        assertEquals(1, refreshedReads)
        assertEquals("Web refreshed", viewModel.state.value.currentTaskSummary("task-66")?.title)
        assertEquals(6L, viewModel.state.value.currentTaskSummary("task-66")?.revision)

        // Deleting task-65 defensively strips 65 from task-66.after in the store.
        assertNull(viewModel.deleteTask(t65))
        assertNull(viewModel.state.value.currentTaskSummary("task-65"))
        assertEquals(emptyList(), viewModel.state.value.currentTaskSummary("task-66")?.after)
    }

    @Test
    fun taskAfterNoticeValidatesAllEventsAndRejectsMalformedPayloads() {
        val actorUuid = "11111111-2222-3333-4444-555555555555"
        val json = Json { ignoreUnknownKeys = true }

        val validCases =
            listOf(
                """{"kind":"task-after","version":1,"event":"unblocked","taskNumber":66,"title":"Ship web","afterTaskNumber":65,"afterTitle":"Schema"}""" to
                    "\uD83D\uDD13 #65 \"Schema\" is done, so #66 \"Ship web\" can start.",
                """{"kind":"task-after","version":1,"event":"closed","taskNumber":66,"title":"Ship web","afterTaskNumber":65,"afterTitle":"Schema"}""" to
                    "\u26D4 #65 \"Schema\" was closed without being done. #66 \"Ship web\" still starts after it and can't start: remove the dependency or close #66.",
                """{"kind":"task-after","version":1,"event":"deleted","taskNumber":66,"title":"Ship web","afterTaskNumber":65,"afterTitle":"Schema"}""" to
                    "\uD83D\uDDD1\uFE0F #65 \"Schema\" was deleted, so #66 \"Ship web\" no longer starts after it.",
                """{"kind":"task-after","version":1,"event":"deleted","taskNumber":66,"title":"Ship web","afterTaskNumber":65,"afterTitle":"Schema","canStart":true}""" to
                    "\uD83D\uDDD1\uFE0F #65 \"Schema\" was deleted, so #66 \"Ship web\" no longer starts after it. #66 can start.",
                """{"kind":"task-after","version":1,"event":"added","taskNumber":66,"title":"Ship web","afterTaskNumber":65,"afterTitle":"Schema","actor":{"kind":"user","id":"$actorUuid","fallback":"Cody"}}""" to
                    "Cody set #66 to start after #65 \"Schema\".",
                """{"kind":"task-after","version":1,"event":"removed","taskNumber":66,"title":"Ship web","afterTaskNumber":65,"afterTitle":"Schema","actor":{"kind":"agent","id":"$actorUuid","fallback":"Archer"}}""" to
                    "Archer removed it: #66 no longer starts after #65 \"Schema\".",
            )
        for ((raw, expectedEnglish) in validCases) {
            val direct = assertNotNull(readTaskAfterNotice(json.parseToJsonElement(raw)), raw)
            assertEquals(expectedEnglish, taskAfterNoticeEnglish(direct))
            val wire = json.decodeFromString(WireActionCardMetadataSerializer, raw)
            val projected = assertNotNull(taskAfterNoticeOf(wire.toMessageItemMetadata()), raw)
            assertEquals(direct, projected)
            assertTrue(direct.toMessageMetadata().keys.all(::isTaskAfterNoticeMetadataKey))
        }

        val invalidCases =
            listOf(
                // Wrong version / unknown event
                """{"kind":"task-after","version":2,"event":"unblocked","taskNumber":66,"title":"Ship","afterTaskNumber":65,"afterTitle":"Schema"}""",
                """{"kind":"task-after","version":1,"event":"reordered","taskNumber":66,"title":"Ship","afterTaskNumber":65,"afterTitle":"Schema"}""",
                // Actor forbidden on unblocked (even explicit null)
                """{"kind":"task-after","version":1,"event":"unblocked","taskNumber":66,"title":"Ship","afterTaskNumber":65,"afterTitle":"Schema","actor":null}""",
                """{"kind":"task-after","version":1,"event":"closed","taskNumber":66,"title":"Ship","afterTaskNumber":65,"afterTitle":"Schema","actor":{"kind":"user","id":"$actorUuid","fallback":"Cody"}}""",
                // Actor required on added/removed & must have lowercase UUID
                """{"kind":"task-after","version":1,"event":"added","taskNumber":66,"title":"Ship","afterTaskNumber":65,"afterTitle":"Schema"}""",
                """{"kind":"task-after","version":1,"event":"added","taskNumber":66,"title":"Ship","afterTaskNumber":65,"afterTitle":"Schema","actor":{"kind":"user","id":"NOT-A-UUID","fallback":"Cody"}}""",
                // canStart only allowed as true on deleted
                """{"kind":"task-after","version":1,"event":"unblocked","taskNumber":66,"title":"Ship","afterTaskNumber":65,"afterTitle":"Schema","canStart":true}""",
                """{"kind":"task-after","version":1,"event":"deleted","taskNumber":66,"title":"Ship","afterTaskNumber":65,"afterTitle":"Schema","canStart":false}""",
                // Blank or multiline title
                """{"kind":"task-after","version":1,"event":"unblocked","taskNumber":66,"title":"Line1\nLine2","afterTaskNumber":65,"afterTitle":"Schema"}""",
                """{"kind":"task-after","version":1,"event":"unblocked","taskNumber":66,"title":"   ","afterTaskNumber":65,"afterTitle":"Schema"}""",
            )
        for (raw in invalidCases) {
            assertNull(readTaskAfterNotice(json.parseToJsonElement(raw)), "expected null for $raw")
            val wire = json.decodeFromString(WireActionCardMetadataSerializer, raw)
            assertNull(taskAfterNoticeOf(wire.toMessageItemMetadata()), "expected projected null for $raw")
        }
    }

    @Test
    fun taskHistoryParsesAfterAddedAndAfterRemovedEvents() {
        val body =
            """{"events":[
                {"id":"e1","eventType":"after_added","actorType":"user","actorName":"Cody","payload":{"afterTaskNumber":65},"createdAt":"2026-12-24T18:00:00Z"},
                {"id":"e2","eventType":"after_removed","actorType":"system","actorName":null,"payload":{"afterTaskNumber":65,"cause":"deleted"},"createdAt":"2026-12-24T18:05:00Z"},
                {"id":"e3","eventType":"after_removed","actorType":"user","actorName":"Cody","payload":{"afterTaskNumber":64},"createdAt":"2026-12-24T18:10:00Z"}
            ]}"""
        val events = assertNotNull(parseTaskHistory(body))
        val rows = events.toTaskHistoryRows()
        assertEquals(3, rows.size)
        assertEquals(TaskHistoryKind.AfterAdded, rows[0].kind)
        assertEquals(TaskHistoryDetail.AfterTask(taskNumber = 65, deleted = false), rows[0].detail)
        assertEquals(TaskHistoryKind.AfterRemoved, rows[1].kind)
        assertEquals(TaskHistoryDetail.AfterTask(taskNumber = 65, deleted = true), rows[1].detail)
        assertEquals(TaskHistoryKind.AfterRemoved, rows[2].kind)
        assertEquals(TaskHistoryDetail.AfterTask(taskNumber = 64, deleted = false), rows[2].detail)
    }
}
