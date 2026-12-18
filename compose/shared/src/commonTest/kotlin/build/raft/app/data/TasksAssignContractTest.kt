package build.raft.app.data

import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Contract tests for the task v2 assignee-write port (task #244).
 *
 * Server contract (botiverse/slock origin/staging tasks.ts, `PATCH
 * /api/tasks/:taskId/assignee`): body `{ assignee: {type:'user'|'agent', id} | null,
 * expectedRevision? }`; explicit `assignee: null` unassigns; 409 +
 * `task state changed concurrently` + `currentRevision` is the lost-OCC signal;
 * 403 without the `assignTasks` capability; 200 returns `{ task: <projected> }`.
 */
class TasksAssignContractTest {
    private val human =
        MemberProfile(MemberId("user-1"), "Artin Host", "artin", MemberKind.Human)
    private val agent =
        MemberProfile(MemberId("agent-1"), "Sacha Agent", "sacha", MemberKind.Agent)

    @Test
    fun assignBodySerializesUserAssignee() {
        assertEquals(
            """{"assignee":{"type":"user","id":"user-1"}}""",
            buildSharedTaskAssignBody(human, expectedRevision = null),
        )
    }

    @Test
    fun unassignBodyKeepsExplicitNullAssigneeKey() {
        // `explicitNulls = false` in tasksJson would drop the key entirely; the
        // server 400s on a missing key, so the explicit null must survive.
        assertEquals("""{"assignee":null}""", buildSharedTaskAssignBody(null, expectedRevision = null))
    }

    @Test
    fun assignBodyIncludesExpectedRevisionWhenPresent() {
        assertEquals(
            """{"assignee":{"type":"user","id":"user-1"},"expectedRevision":42}""",
            buildSharedTaskAssignBody(human, expectedRevision = 42L),
        )
        assertEquals(
            """{"assignee":null,"expectedRevision":7}""",
            buildSharedTaskAssignBody(null, expectedRevision = 7L),
        )
    }

    @Test
    fun systemMemberIsNotAssignable() {
        val system = MemberProfile(MemberId("sys-1"), "System", "system", MemberKind.System)
        assertFailsWith<IllegalArgumentException> {
            buildSharedTaskAssignBody(system, expectedRevision = null)
        }
    }

    @Test
    fun assignSuccessMapsProjectedTask() = runBlocking {
        val response = HomeNetworkResponse(code = 200, bodyText = taskBody(assigneeType = "user", assigneeId = "user-1"))
        val result = response.toTaskAssignActionResult()
        val content = assertIs<DataResult.Content<TaskActionResult>>(result)
        assertEquals(MemberId("user-1"), content.data.task.assignee?.id)
        assertEquals(42L, content.data.task.revision)
    }
    @Test
    fun assignLostOccRaceMapsToConflictCode() {
        val payload = """{"error":"task state changed concurrently","currentRevision":9}"""
        val response =
            HomeNetworkResponse(code = 409, bodyText = null, errorBodyText = payload)
        val result = response.toTaskAssignActionResult()
        val error = assertIs<DataResult.Error>(result)
        assertEquals(TASKS_ASSIGN_CONFLICT, error.error.code)
        assertTrue(error.error.retryable)
    }

    @Test
    fun assignWithoutCapabilityMapsToNoPermission() {
        val response =
            HomeNetworkResponse(code = 403, bodyText = null, errorBodyText = """{"error":"You do not have permission to assign tasks"}""")
        val result = response.toTaskAssignActionResult()
        val blocked = assertIs<DataResult.NoPermission>(result)
        assertEquals("tasks_403", blocked.blocker.code)
    }

    @Test
    fun assignSuccessWithoutTaskProjectionIsContractMismatch() {
        val response = HomeNetworkResponse(code = 200, bodyText = """{"task":null}""")
        val result = response.toTaskAssignActionResult()
        val error = assertIs<DataResult.Error>(result)
        assertEquals("tasks_assign_contract_mismatch", error.error.code)
    }

    @Test
    fun typedClientSendsAssignPatchToCanonicalRoute() = runBlocking {
        val transport = RecordingAssignApi()
        val client = RaftTasksApiClient(transport)

        client.assignTask(
            ServerId("server-1"),
            TaskId("task-9"),
            assignee = human,
            expectedRevision = 42L,
        )

        assertEquals(1, transport.calls.size)
        val (taskId, body) = transport.calls.single()
        assertEquals(TaskId("task-9"), taskId)
        assertEquals(
            """{"assignee":{"type":"user","id":"user-1"},"expectedRevision":42}""",
            body,
        )
    }

    @Test
    fun assignBodyIncludesNormalizedAnswersOnlyWithReason() {
        assertEquals(
            """{"assignee":{"type":"user","id":"user-1"},"reason":"When to ship?","answers":["Ship Friday","Wait for Monday"]}""",
            buildSharedTaskAssignBody(
                assignee = human,
                expectedRevision = null,
                reason = "  When to ship? ",
                answers = listOf("  Ship Friday ", "", "ship friday", "Wait for Monday"),
            ),
        )
        // Answers without a reason are dropped so the request matches the server contract.
        assertEquals(
            """{"assignee":{"type":"user","id":"user-1"}}""",
            buildSharedTaskAssignBody(
                assignee = human,
                expectedRevision = null,
                reason = "   ",
                answers = listOf("Ship Friday"),
            ),
        )
        // Unassign also drops reason and answers.
        assertEquals(
            """{"assignee":null}""",
            buildSharedTaskAssignBody(
                assignee = null,
                expectedRevision = null,
                reason = "Because",
                answers = listOf("Yes"),
            ),
        )
    }

    @Test
    fun typedClientSendsAssignPatchWithReasonAndAnswers() = runBlocking {
        val transport = RecordingAssignApi()
        val client = RaftTasksApiClient(transport)

        client.assignTask(
            ServerId("server-1"),
            TaskId("task-9"),
            assignee = agent,
            expectedRevision = 12L,
            reason = "Pick one",
            answers = listOf("Yes", "No"),
        )

        assertEquals(1, transport.calls.size)
        val (taskId, body) = transport.calls.single()
        assertEquals(TaskId("task-9"), taskId)
        assertEquals(
            """{"assignee":{"type":"agent","id":"agent-1"},"expectedRevision":12,"reason":"Pick one","answers":["Yes","No"]}""",
            body,
        )
    }

    @Test
    fun assignBodyIncludesAnswerIndexOnlyWithAssigneeReasonAndValidRange() {
        // Valid tapped answer with reason sends answerIndex (0..3).
        assertEquals(
            """{"assignee":{"type":"agent","id":"agent-1"},"expectedRevision":7,"reason":"Wait for the fix","answerIndex":1}""",
            buildSharedTaskAssignBody(
                assignee = agent,
                expectedRevision = 7L,
                reason = "Wait for the fix",
                answerIndex = 1,
            ),
        )
        // Own note (no answerIndex) omits answerIndex.
        assertEquals(
            """{"assignee":{"type":"agent","id":"agent-1"},"expectedRevision":7,"reason":"My own note"}""",
            buildSharedTaskAssignBody(
                assignee = agent,
                expectedRevision = 7L,
                reason = "My own note",
            ),
        )
        // Blank reason drops both reason and answerIndex (server 400s answerIndex without reason).
        assertEquals(
            """{"assignee":{"type":"agent","id":"agent-1"},"expectedRevision":7}""",
            buildSharedTaskAssignBody(
                assignee = agent,
                expectedRevision = 7L,
                reason = "   ",
                answerIndex = 0,
            ),
        )
        // Unassign drops answerIndex.
        assertEquals(
            """{"assignee":null,"expectedRevision":7}""",
            buildSharedTaskAssignBody(
                assignee = null,
                expectedRevision = 7L,
                reason = "Wait for the fix",
                answerIndex = 0,
            ),
        )
        // Out-of-range indices (<0 or >= TASK_ASSIGN_ANSWERS_MAX) are dropped so server never 400s.
        assertEquals(
            """{"assignee":{"type":"agent","id":"agent-1"},"expectedRevision":7,"reason":"Wait for the fix"}""",
            buildSharedTaskAssignBody(
                assignee = agent,
                expectedRevision = 7L,
                reason = "Wait for the fix",
                answerIndex = -1,
            ),
        )
        assertEquals(
            """{"assignee":{"type":"agent","id":"agent-1"},"expectedRevision":7,"reason":"Wait for the fix"}""",
            buildSharedTaskAssignBody(
                assignee = agent,
                expectedRevision = 7L,
                reason = "Wait for the fix",
                answerIndex = TASK_ASSIGN_ANSWERS_MAX,
            ),
        )
    }

    @Test
    fun handoffAnswerIndexRemapsPastSkippedEntriesAndEnforcesServerCap() {
        val offeredWithOverlong = listOf("x".repeat(TASK_ASSIGN_ANSWER_MAX_LENGTH + 1), "Ship Friday", "Wait for Monday")
        val drawn = drawnTaskHandoffAnswers(offeredWithOverlong)
        assertEquals(listOf("Ship Friday", "Wait for Monday"), drawn)
        assertEquals(1, taskHandoffAnswerIndexOrNull(offeredWithOverlong, drawn[0]))
        assertEquals(2, taskHandoffAnswerIndexOrNull(offeredWithOverlong, drawn[1]))
        assertNull(taskHandoffAnswerIndexOrNull(offeredWithOverlong, "Not offered"))
        assertNull(taskHandoffAnswerIndexOrNull(null, "Ship Friday"))

        // An answer at stored index >= TASK_ASSIGN_ANSWERS_MAX (4) cannot send an out-of-range index.
        val pastCap = listOf("x".repeat(81), "x".repeat(82), "x".repeat(83), "x".repeat(84), "Ship Friday")
        assertEquals(listOf("Ship Friday"), drawnTaskHandoffAnswers(pastCap))
        assertNull(taskHandoffAnswerIndexOrNull(pastCap, "Ship Friday"))
    }

    @Test
    fun handBackTaskForwardsAnswerIndexThroughViewModelRepositoryAndDataSourceToPatchWire() = runTest {
        val transport = RecordingAssignApi()
        val dataSource = SharedTasksDataSource(api = transport)
        val repository = SharedTasksDataRepository(remoteDataSource = dataSource)
        val authStore =
            InMemoryRaftAuthSessionStore(
                StoredAuthSession(
                    user = StoredAuthUser(id = "user-1", email = "user@slock.ai"),
                    accessToken = "token",
                    refreshToken = "refresh",
                    selectedServerId = "server-1",
                ),
            )
        val viewModel =
            SharedTasksViewModel(
                authStore = authStore,
                dataSource = dataSource,
                runtimeScopeOverride = backgroundScope,
                useCase = SharedTasksUseCase(authStore = authStore, repository = repository),
            )
        val task =
            TaskSummary(
                id = TaskId("task-9"),
                title = "Task #9: assignee",
                status = TaskStatus.Todo,
                updatedAtLabel = "",
                revision = 7L,
            )

        assertNull(
            viewModel.handBackTask(
                task = task,
                assignee = agent,
                expectedRevision = 7L,
                reason = "Wait for the fix",
                answerIndex = 2,
            ),
        )
        assertNull(
            viewModel.handBackTask(
                task = task,
                assignee = agent,
                expectedRevision = 7L,
                reason = "Custom note",
                answerIndex = null,
            ),
        )

        assertEquals(
            listOf(
                TaskId("task-9") to """{"assignee":{"type":"agent","id":"agent-1"},"expectedRevision":7,"reason":"Wait for the fix","answerIndex":2}""",
                TaskId("task-9") to """{"assignee":{"type":"agent","id":"agent-1"},"expectedRevision":7,"reason":"Custom note"}""",
            ),
            transport.calls,
        )
    }

    private class RecordingAssignApi : RaftTasksApi {
        val calls = mutableListOf<Pair<TaskId, String>>()

        override suspend fun serverTasks(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
            HomeNetworkResponse(code = 501, bodyText = null)

        override suspend fun updateTaskStatus(taskId: TaskId, status: TaskStatus): HomeNetworkResponse =
            HomeNetworkResponse(code = 501, bodyText = null)

        override suspend fun assignTask(serverId: ServerId, taskId: TaskId, bodyText: String): HomeNetworkResponse {
            calls += taskId to bodyText
            return HomeNetworkResponse(code = 200, bodyText = taskBody(assigneeType = "user", assigneeId = "user-1"))
        }
    }

    private companion object {
        fun taskBody(assigneeType: String?, assigneeId: String?): String {
            val claimed =
                if (assigneeType == null || assigneeId == null) {
                    ""
                } else {
                    ""","claimedByType":"$assigneeType","claimedById":"$assigneeId","claimedByName":"Artin Host""""
                }
            return """{"task":{"id":"task-9","channelId":"channel-1","taskNumber":9,"title":"Task #9: assignee","status":"todo","createdByType":"user","createdById":"user-1"$claimed,"revision":42}}"""
        }
    }
}
