package build.raft.app

import build.raft.app.data.TaskHistoryEvent
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.designsystem.components.raftComboboxFilter
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Web parity `botiverse/slock#18376` (`packages/web/tests/taskRecentAssignees.test.ts` at `124c5349f1`):
 * Task Assignee picker prioritizes a task's recent assignees from `assignee_changed` history
 * (newest first, current assignee leading when history exists), drops non-members and malformed
 * payloads, preserves relative order for everyone else, and keeps that order during search.
 */
class TaskConversationRecentAssigneesTest {
    private val ann = MemberProfile(id = MemberId("ann"), displayName = "Ann", handle = "ann", kind = MemberKind.Human)
    private val bob = MemberProfile(id = MemberId("bob"), displayName = "Bob", handle = "bob", kind = MemberKind.Human)
    private val cat = MemberProfile(id = MemberId("cat"), displayName = "Cat", handle = "cat", kind = MemberKind.Human)
    private val yan = MemberProfile(id = MemberId("yan"), displayName = "Yan", handle = "yan", kind = MemberKind.Agent)
    private val zed = MemberProfile(id = MemberId("zed"), displayName = "Zed", handle = "zed", kind = MemberKind.Agent)

    private val allMembers = listOf(zed, cat, yan, bob, ann)
    private val candidateKeys = setOf("user:ann", "user:bob", "user:cat", "agent:zed", "agent:yan")

    private fun event(
        id: String,
        eventType: String,
        payload: JsonObject = JsonObject(emptyMap()),
    ): TaskHistoryEvent =
        TaskHistoryEvent(
            id = id,
            eventType = eventType,
            actorType = "user",
            actorName = "artin",
            createdAt = "2026-12-06T03:00:00.000Z",
            payload = payload,
        )

    private fun changed(
        id: String,
        assigneeType: String? = null,
        assigneeId: String? = null,
        previousAssigneeType: String? = null,
        previousAssigneeId: String? = null,
    ): TaskHistoryEvent =
        event(
            id = id,
            eventType = "assignee_changed",
            payload =
                buildJsonObject {
                    if (assigneeType != null) put("assigneeType", JsonPrimitive(assigneeType)) else put("assigneeType", JsonNull)
                    if (assigneeId != null) put("assigneeId", JsonPrimitive(assigneeId)) else put("assigneeId", JsonNull)
                    if (previousAssigneeType != null) put("previousAssigneeType", JsonPrimitive(previousAssigneeType))
                    if (previousAssigneeId != null) put("previousAssigneeId", JsonPrimitive(previousAssigneeId))
                },
        )

    @Test
    fun recentOwnersComeNewestFirstEachEventsAssigneeBeforePrevious() {
        val history =
            listOf(
                event("e1", "created", buildJsonObject { put("taskNumber", JsonPrimitive(1)); put("status", JsonPrimitive("todo")) }),
                changed("e2", assigneeType = "user", assigneeId = "ann"),
                changed("e3", assigneeType = "agent", assigneeId = "zed", previousAssigneeType = "user", previousAssigneeId = "ann"),
                event("e4", "status_changed", buildJsonObject { put("from", JsonPrimitive("todo")); put("to", JsonPrimitive("in_progress")) }),
                changed("e5", assigneeType = "user", assigneeId = "bob", previousAssigneeType = "agent", previousAssigneeId = "zed"),
            )

        assertEquals(
            listOf("user:bob", "agent:zed", "user:ann"),
            recentTaskAssigneeHistoryKeys(history, current = bob, candidateKeys = candidateKeys),
        )
        assertEquals(
            listOf(bob, zed, ann, cat, yan),
            taskConversationAssigneeCandidates(allMembers, history = history, current = bob),
        )
    }

    @Test
    fun unassignEventStillListsPreviousOwnerAndCurrentAssigneeLeads() {
        val history =
            listOf(
                changed("e1", assigneeType = "user", assigneeId = "ann"),
                changed("e2", assigneeType = null, assigneeId = null, previousAssigneeType = "user", previousAssigneeId = "ann"),
                changed("e3", assigneeType = "agent", assigneeId = "yan"),
            )

        assertEquals(
            listOf("agent:yan", "user:ann"),
            recentTaskAssigneeHistoryKeys(history, current = yan, candidateKeys = candidateKeys),
        )
        assertEquals(
            listOf("user:ann"),
            recentTaskAssigneeHistoryKeys(history.take(2), current = null, candidateKeys = candidateKeys),
        )
    }

    @Test
    fun nonMembersAndMalformedPayloadsAreDroppedAndNoHistoryKeepsUsualOrder() {
        val history =
            listOf(
                changed("e1", assigneeType = "user", assigneeId = "gone"),
                changed("e2", assigneeType = "robot", assigneeId = "cat"),
                event(
                    "e3",
                    "assignee_changed",
                    buildJsonObject {
                        put("assigneeType", JsonPrimitive("user"))
                        put("assigneeId", JsonPrimitive(42))
                    },
                ),
                event("e4", "assignee_changed", JsonObject(emptyMap())),
                changed("e5", assigneeType = "user", assigneeId = "cat", previousAssigneeType = "user", previousAssigneeId = "gone"),
            )

        assertEquals(
            listOf("user:cat"),
            recentTaskAssigneeHistoryKeys(history, current = cat, candidateKeys = candidateKeys),
        )
        assertEquals(
            emptyList(),
            recentTaskAssigneeHistoryKeys(emptyList(), current = cat, candidateKeys = candidateKeys),
        )
        assertEquals(
            emptyList(),
            recentTaskAssigneeHistoryKeys(listOf(event("e0", "created")), current = cat, candidateKeys = candidateKeys),
        )
        // Without assignee history, current assignee is NOT hoisted ahead of standard humans-then-agents order.
        assertEquals(
            listOf(ann, bob, cat, yan, zed),
            taskConversationAssigneeCandidates(allMembers, history = listOf(event("e0", "created")), current = zed),
        )
    }

    @Test
    fun searchFilterPreservesRecentAssigneeOrderingAndAlwaysKeepsUnassigned() {
        val history =
            listOf(
                changed("e1", assigneeType = "user", assigneeId = "bob"),
                changed("e2", assigneeType = "agent", assigneeId = "yan", previousAssigneeType = "user", previousAssigneeId = "bob"),
            )
        val ordered = taskConversationAssigneeCandidates(allMembers, history = history, current = yan)
        assertEquals(listOf(yan, bob, ann, cat, zed), ordered)

        // Empty query keeps Unassigned first, then recent owners (Yan, Bob), then humans, then agents.
        val filteredAll = raftComboboxFilter(taskConversationAssigneeOptions(ordered, "Unassigned", ""), "")
        assertEquals(
            listOf(
                TaskConversationUnassignedOptionId,
                yan.taskConversationAssigneeOptionId(),
                bob.taskConversationAssigneeOptionId(),
                ann.taskConversationAssigneeOptionId(),
                cat.taskConversationAssigneeOptionId(),
                zed.taskConversationAssigneeOptionId(),
            ),
            filteredAll.map { it.value },
        )

        // Query matching BOTH a recent agent ("Yan") and non-recent humans ("Ann", "Cat") keeps
        // Unassigned first, then the recent owner ("Yan") ahead of non-recent humans ("Ann", "Cat").
        val filteredA = raftComboboxFilter(taskConversationAssigneeOptions(ordered, "Unassigned", "a"), "a")
        assertEquals(
            listOf(
                TaskConversationUnassignedOptionId,
                yan.taskConversationAssigneeOptionId(),
                ann.taskConversationAssigneeOptionId(),
                cat.taskConversationAssigneeOptionId(),
            ),
            filteredA.map { it.value },
        )

        // Query that does not match "Unassigned" or localized "未分配" still preserves Unassigned first.
        val filteredZed = raftComboboxFilter(taskConversationAssigneeOptions(ordered, "Unassigned", "zed"), "zed")
        assertEquals(
            listOf(TaskConversationUnassignedOptionId, zed.taskConversationAssigneeOptionId()),
            filteredZed.map { it.value },
        )
        val filteredZh = raftComboboxFilter(taskConversationAssigneeOptions(ordered, "未分配", "bob"), "bob")
        assertEquals(
            listOf(TaskConversationUnassignedOptionId, bob.taskConversationAssigneeOptionId()),
            filteredZh.map { it.value },
        )
        val filteredNoMember = raftComboboxFilter(taskConversationAssigneeOptions(ordered, "Unassigned", "zzz"), "zzz")
        assertEquals(
            listOf(TaskConversationUnassignedOptionId),
            filteredNoMember.map { it.value },
        )
    }
}
