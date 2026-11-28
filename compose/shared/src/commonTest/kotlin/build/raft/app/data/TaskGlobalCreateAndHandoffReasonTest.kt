package build.raft.app.data

import build.raft.app.CreateTaskChannelOption
import build.raft.app.TaskCreateMessageErrorStrings
import build.raft.app.TaskCreateMessageFlow
import build.raft.app.TaskCreateMessageOutcome
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.resolveTaskCreateMessageError
import build.raft.app.taskAssigneePickAsksHandoffReason
import build.raft.app.taskFromMessage
import build.raft.app.writableTaskCreateChannels
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class TaskGlobalCreateAndHandoffReasonTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val alice = MemberProfile(id = MemberId("user-alice"), displayName = "Alice", handle = "alice", kind = MemberKind.Human)
    private val bob = MemberProfile(id = MemberId("user-bob"), displayName = "Bob", handle = "bob", kind = MemberKind.Human)
    private val reef = MemberProfile(id = MemberId("agent-reef"), displayName = "Reef", handle = "Reef", kind = MemberKind.Agent)

    @Test
    fun taskFromMessageSplitsFirstLineAndDescription() {
        assertNull(taskFromMessage(""))
        assertNull(taskFromMessage("   \n  \t  "))
        assertEquals(TaskCreateDraft(title = "Ship 1.32"), taskFromMessage("  Ship 1.32  "))
        assertEquals(
            TaskCreateDraft(title = "Ship 1.32", description = null),
            taskFromMessage("Ship 1.32\n   \n  "),
        )
        assertEquals(
            TaskCreateDraft(title = "Ship 1.32", description = "Line 2\nLine 3"),
            taskFromMessage("  Ship 1.32  \n\nLine 2\nLine 3  "),
        )
    }

    @Test
    fun writableTaskCreateChannelsFiltersAndSortsAlphabetic() {
        fun proj(
            id: String,
            title: String,
            kind: ConversationKind = ConversationKind.Channel,
            channelKind: String = "channel",
            joined: Boolean = true,
            archived: Boolean = false,
            loungeAgentId: String? = null,
            serverId: String = "srv-1",
        ) = SharedConversationDirectoryProjection(
            serverId = serverId,
            canonicalChannelId = id,
            aliases = emptySet(),
            conversationKind = kind,
            surfaceKind = channelKind,
            channelKind = channelKind,
            title = title,
            joined = joined,
            archived = archived,
            loungeAgentId = loungeAgentId,
        )

        val directory =
            SharedConversationDirectoryState(
                projectionsByCanonicalId =
                    mapOf(
                        "c-z" to proj("c-z", "#zeta"),
                        "c-a" to proj("c-a", "alpha", channelKind = "private"),
                        "c-j" to proj("c-j", "joint-ops", kind = ConversationKind.Joint, channelKind = "joint"),
                        "c-all" to proj("c-all", "all", joined = false),
                        "c-unjoined" to proj("c-unjoined", "unjoined", joined = false),
                        "c-archived" to proj("c-archived", "archived", archived = true),
                        "c-lounge" to proj("c-lounge", "lounge", loungeAgentId = "agent-1"),
                        "c-dm" to proj("c-dm", "dm-alice", kind = ConversationKind.DirectMessage, channelKind = "dm"),
                        "c-other" to proj("c-other", "other-server", serverId = "srv-2"),
                    )
            )

        assertEquals(
            listOf(
                CreateTaskChannelOption(ChannelId("c-all"), "#all", "all"),
                CreateTaskChannelOption(ChannelId("c-a"), "#alpha", "alpha"),
                CreateTaskChannelOption(ChannelId("c-j"), "#joint-ops", "joint-ops"),
                CreateTaskChannelOption(ChannelId("c-z"), "#zeta", "zeta"),
            ),
            writableTaskCreateChannels(directory, "srv-1"),
        )
    }

    @Test
    fun buildSharedTasksCreateBodyEncodesDescriptionAndSourceRandomId() {
        val body =
            buildSharedTasksCreateBody(
                drafts = listOf(TaskCreateDraft(title = "  Fix bug ", description = "  Details  ")),
                status = TaskStatus.InProgress,
                sourceRandomId = "  rand-123  ",
            )
        val obj = json.parseToJsonElement(body).jsonObject
        assertEquals("in_progress", obj["status"]?.jsonPrimitive?.content)
        assertEquals("rand-123", obj["sourceRandomId"]?.jsonPrimitive?.content)
        val task = obj["tasks"]!!.jsonArray.single().jsonObject
        assertEquals("Fix bug", task["title"]?.jsonPrimitive?.content)
        assertEquals("Details", task["description"]?.jsonPrimitive?.content)

        // sourceRandomId is omitted when creating from an existing sourceMessageId
        val fromMsgBody =
            buildSharedTasksCreateBody(
                drafts = listOf(TaskCreateDraft(title = "From msg", sourceMessageId = MessageId("m-1"))),
                status = TaskStatus.Todo,
                sourceRandomId = "rand-456",
            )
        val fromMsgObj = json.parseToJsonElement(fromMsgBody).jsonObject
        assertNull(fromMsgObj["sourceRandomId"])
    }

    @Test
    fun buildSharedTaskAssignBodyNormalizesAndOmitsReasonWhenUnassigningOrBlank() {
        val withReason =
            buildSharedTaskAssignBody(
                assignee = bob,
                expectedRevision = 4L,
                reason = "  waiting\non   API\tschema  ",
            )
        val withReasonObj = json.parseToJsonElement(withReason).jsonObject
        assertEquals("waiting on API schema", withReasonObj["reason"]?.jsonPrimitive?.content)
        assertEquals(4L, withReasonObj["expectedRevision"]?.jsonPrimitive?.content?.toLong())

        val blankReason = buildSharedTaskAssignBody(assignee = bob, expectedRevision = null, reason = "   \n  ")
        assertNull(json.parseToJsonElement(blankReason).jsonObject["reason"])

        val unassignWithReason = buildSharedTaskAssignBody(assignee = null, expectedRevision = 2L, reason = "should drop")
        assertNull(json.parseToJsonElement(unassignWithReason).jsonObject["reason"])

        val longReason = "a".repeat(600)
        assertEquals(TaskAssignReasonMaxLength, taskAssignReasonOrNull(bob, longReason)?.length)
    }

    @Test
    fun taskAssigneePickAsksHandoffReasonMatchesWebRules() {
        assertFalse(taskAssigneePickAsksHandoffReason(null, "user-alice"))
        assertFalse(taskAssigneePickAsksHandoffReason(alice, "user-alice"))
        assertFalse(taskAssigneePickAsksHandoffReason(bob, null))
        assertTrue(taskAssigneePickAsksHandoffReason(bob, "user-alice"))
        assertTrue(taskAssigneePickAsksHandoffReason(reef, "user-alice"))
        assertTrue(taskAssigneePickAsksHandoffReason(reef, null))
        // Agent with same raw id string as human viewer still triggers handoff prompt
        val agentSameId = reef.copy(id = MemberId("user-alice"))
        assertTrue(taskAssigneePickAsksHandoffReason(agentSameId, "user-alice"))
    }

    @Test
    fun taskHistoryParsesAssigneeChangedReason() {
        val raw =
            """
            {
              "events": [
                {
                  "id": "ev-1",
                  "eventType": "assignee_changed",
                  "actorType": "user",
                  "actorName": "Alice",
                  "createdAt": "2026-11-28T10:00:00Z",
                  "payload": {
                    "assigneeType": "agent",
                    "assigneeId": "agent-reef",
                    "reason": "Need Android verification"
                  }
                }
              ]
            }
            """.trimIndent()
        val rows = requireNotNull(parseTaskHistory(raw)).toTaskHistoryRows()
        val detail = assertIs<TaskHistoryDetail.Assigned>(rows.single().detail)
        assertEquals("agent", detail.assigneeType)
        assertEquals("agent-reef", detail.assigneeId)
        assertEquals("Need Android verification", detail.reason)
    }

    @Test
    fun taskCreateMessageFlowRetriesOnceOnSourceRandomIdReusedAndMapsRefusalCodes() = runTest {
        val errorStrings =
            TaskCreateMessageErrorStrings(
                joinFirst = "JOIN_FIRST",
                readOnly = "READ_ONLY",
                archived = "ARCHIVED",
                accessChanged = "ACCESS_CHANGED",
                messageTooLong = "TOO_LONG",
                fallback = "FALLBACK",
            )
        assertEquals("JOIN_FIRST", resolveTaskCreateMessageError("channel_membership_required", null, errorStrings))
        assertEquals("READ_ONLY", resolveTaskCreateMessageError("quota_read_only", null, errorStrings))
        assertEquals("ARCHIVED", resolveTaskCreateMessageError("channel_archived", null, errorStrings))
        assertEquals("ACCESS_CHANGED", resolveTaskCreateMessageError("channel_access_changed", null, errorStrings))
        assertEquals("TOO_LONG", resolveTaskCreateMessageError("task_source_message_too_long", null, errorStrings))
        assertEquals("Custom error", resolveTaskCreateMessageError("other", "Custom error", errorStrings))

        val seenRandomIds = mutableListOf<String?>()
        var call = 0
        val fakeApi =
            object : RaftTasksApi {
                override suspend fun serverTasks(serverId: ServerId, priority: DataRequestPriority) =
                    HomeNetworkResponse(200, """{"tasks":[]}""")

                override suspend fun updateTaskStatus(taskId: TaskId, status: TaskStatus) =
                    HomeNetworkResponse(501, null)

                override suspend fun createTasks(
                    serverId: ServerId,
                    channelId: ChannelId,
                    drafts: List<TaskCreateDraft>,
                    priority: DataRequestPriority,
                    status: TaskStatus?,
                    sourceRandomId: String?,
                ): HomeNetworkResponse {
                    seenRandomIds += sourceRandomId
                    call += 1
                    return if (call == 1) {
                        HomeNetworkResponse(
                            code = 409,
                            bodyText = """{"error":"reused","code":"source_random_id_reused"}""",
                            errorBodyText = """{"error":"reused","code":"source_random_id_reused"}""",
                        )
                    } else {
                        HomeNetworkResponse(
                            code = 201,
                            bodyText =
                                """{"tasks":[{"id":"t-1","channelId":"c-1","taskNumber":99,"title":"${drafts.single().title}","status":"todo"}]}""",
                        )
                    }
                }
            }
        var minted = 0
        val flow = TaskCreateMessageFlow(mintSourceRandomId = { "uuid-${++minted}" })
        flow.open(defaultChannelId = ChannelId("c-1"))
        val outcome =
            flow.submit(
                channelId = ChannelId("c-1"),
                draft = TaskCreateDraft(title = "Ship parity"),
                status = TaskStatus.Todo,
                serverId = "srv-1",
                tasksDataSource = SharedTasksDataSource(fakeApi),
                tasksDataStore = null,
                errorStrings = errorStrings,
            )
        val created = assertIs<TaskCreateMessageOutcome.Created>(outcome)
        assertEquals(listOf<String?>("uuid-1", "uuid-2"), seenRandomIds.toList())
        assertEquals("t-1", created.tasks.single().id.value)
        assertFalse(flow.isOpen)
    }
}
