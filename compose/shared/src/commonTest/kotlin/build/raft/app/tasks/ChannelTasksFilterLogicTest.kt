package build.raft.app.tasks

import build.raft.app.channelTasksSelectedOptionLabels
import build.raft.app.data.ChannelTasksScope
import build.raft.app.data.ChannelTasksScopeCounts
import build.raft.app.data.TasksContent
import build.raft.app.data.TasksPresentationIntent
import build.raft.app.data.TasksPresentationState
import build.raft.app.data.TasksUnassignedAssigneeFilterId
import build.raft.app.data.channelTasksScopeCounts
import build.raft.app.data.isChannelTaskActive
import build.raft.app.data.isChannelTaskForViewer
import build.raft.app.data.reduce
import build.raft.app.data.tasksIdentityFilterId
import build.raft.app.data.visibleContent
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.tasksIdentityComboboxOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChannelTasksFilterLogicTest {
    private val viewer = member("u-me", "Alex", "alex", MemberKind.Human)
    private val cindy = member("agent-cindy", "Cindy", "cindy", MemberKind.Agent)
    private val builder = member("agent-builder", "Builder", "builder", MemberKind.Agent)
    private val people = listOf(viewer, cindy, builder)

    @Test
    fun activeCountsIncludeOnlyActiveStatusesAndExcludeBacklogDoneClosedUnknown() {
        assertTrue(TaskStatus.Todo.isChannelTaskActive())
        assertTrue(TaskStatus.InProgress.isChannelTaskActive())
        assertTrue(TaskStatus.InReview.isChannelTaskActive())
        assertFalse(TaskStatus.Backlog.isChannelTaskActive())
        assertFalse(TaskStatus.Done.isChannelTaskActive())
        assertFalse(TaskStatus.Closed.isChannelTaskActive())
        assertFalse(TaskStatus.Unknown.isChannelTaskActive())

        val tasks =
            listOf(
                task("t1", TaskStatus.InProgress, creator = viewer, assignee = cindy),
                task("t2", TaskStatus.InProgress, creator = viewer, assignee = builder),
                task("t3", TaskStatus.InProgress, creator = cindy, assignee = viewer),
                task("t4", TaskStatus.Todo, creator = builder, assignee = null),
                task("t5", TaskStatus.Todo, creator = viewer, assignee = builder),
                task("t6", TaskStatus.Todo, creator = cindy, assignee = cindy),
                // Terminal / deferred statuses must NOT be counted on All or For me.
                task("t7", TaskStatus.Backlog, creator = viewer, assignee = viewer),
                task("t8", TaskStatus.Done, creator = viewer, assignee = viewer),
                task("t9", TaskStatus.Closed, creator = viewer, assignee = viewer),
                task("t10", TaskStatus.Unknown, creator = viewer, assignee = viewer),
            )

        assertEquals(
            ChannelTasksScopeCounts(allActive = 6, forMeActive = 1),
            tasks.channelTasksScopeCounts(viewerUserId = "u-me"),
        )
        assertEquals(
            ChannelTasksScopeCounts(allActive = 6, forMeActive = 0),
            tasks.channelTasksScopeCounts(viewerUserId = null),
        )
    }

    @Test
    fun forMeMatchesOnlyHumanViewerNotAgentWithSameId() {
        val agentSameId = member("u-me", "Impostor Bot", "bot", MemberKind.Agent)
        assertTrue(task("t1", TaskStatus.Todo, creator = cindy, assignee = viewer).isChannelTaskForViewer("u-me"))
        assertFalse(task("t2", TaskStatus.Todo, creator = cindy, assignee = agentSameId).isChannelTaskForViewer("u-me"))
        assertFalse(task("t3", TaskStatus.Todo, creator = cindy, assignee = null).isChannelTaskForViewer("u-me"))
    }

    @Test
    fun forMeAndAssigneeExcludeEachOtherWhileCreatorStaysWithEither() {
        val initial =
            TasksPresentationState.Default
                .reduce(TasksPresentationIntent.ToggleCreator(cindy.tasksIdentityFilterId()))
                .reduce(TasksPresentationIntent.ToggleAssignee(TasksUnassignedAssigneeFilterId))
        assertEquals(ChannelTasksScope.All, initial.channelScope)
        assertEquals(setOf(cindy.tasksIdentityFilterId()), initial.selectedCreatorIds)
        assertEquals(setOf(TasksUnassignedAssigneeFilterId), initial.selectedAssigneeIds)

        // Switching to For me clears assignees but preserves creator.
        val forMe = initial.reduce(TasksPresentationIntent.SelectChannelScope(ChannelTasksScope.ForMe))
        assertEquals(ChannelTasksScope.ForMe, forMe.channelScope)
        assertEquals(emptySet(), forMe.selectedAssigneeIds)
        assertEquals(setOf(cindy.tasksIdentityFilterId()), forMe.selectedCreatorIds)

        // Switching back to All does not bring cleared assignees back.
        val backToAll = forMe.reduce(TasksPresentationIntent.SelectChannelScope(ChannelTasksScope.All))
        assertEquals(ChannelTasksScope.All, backToAll.channelScope)
        assertEquals(emptySet(), backToAll.selectedAssigneeIds)
        assertEquals(setOf(cindy.tasksIdentityFilterId()), backToAll.selectedCreatorIds)

        // Choosing an assignee while in For me returns to All and preserves creator.
        val pickedAssignee = forMe.reduce(TasksPresentationIntent.ToggleAssignee(builder.tasksIdentityFilterId()))
        assertEquals(ChannelTasksScope.All, pickedAssignee.channelScope)
        assertEquals(setOf(builder.tasksIdentityFilterId()), pickedAssignee.selectedAssigneeIds)
        assertEquals(setOf(cindy.tasksIdentityFilterId()), pickedAssignee.selectedCreatorIds)
    }

    @Test
    fun channelAssigneeOptionsOmitAssignedToMeAndViewerRowWhileCreatorKeepsCreatedByMe() {
        val assigneeOptions =
            tasksIdentityComboboxOptions(
                members = people,
                viewerUserId = "u-me",
                selfLabel = null,
                unassignedLabel = "Unassigned",
                queryOnly = false,
            )
        assertEquals(
            listOf(TasksUnassignedAssigneeFilterId, builder.tasksIdentityFilterId(), cindy.tasksIdentityFilterId()),
            assigneeOptions.map { it.value },
        )
        assertTrue(assigneeOptions.none { it.label == "Assigned to me" || it.label == "Alex" })

        val creatorOptions =
            tasksIdentityComboboxOptions(
                members = people,
                viewerUserId = "u-me",
                selfLabel = "Created by me",
                unassignedLabel = null,
                queryOnly = false,
            )
        assertEquals(
            listOf("user:u-me", builder.tasksIdentityFilterId(), cindy.tasksIdentityFilterId()),
            creatorOptions.map { it.value },
        )
        assertEquals("Created by me", creatorOptions.first().label)
    }

    @Test
    fun visibleContentAppliesChannelScopeCreatorAndAssigneeRules() {
        val content =
            TasksContent(
                summaryCounts = emptyMap(),
                tasks =
                    listOf(
                        task("t1", TaskStatus.InProgress, creator = viewer, assignee = cindy),
                        task("t2", TaskStatus.InProgress, creator = viewer, assignee = builder),
                        task("t3", TaskStatus.InProgress, creator = cindy, assignee = viewer),
                        task("t4", TaskStatus.Todo, creator = builder, assignee = null),
                        task("t5", TaskStatus.Todo, creator = builder, assignee = viewer),
                    ),
            )

        // For me + Creator: Cindy -> only t3 (assigned to viewer AND created by Cindy).
        val forMeByCindy =
            content.visibleContent(
                selectedFilter = null,
                presentationState =
                    TasksPresentationState.Default
                        .reduce(TasksPresentationIntent.SelectChannelScope(ChannelTasksScope.ForMe))
                        .reduce(TasksPresentationIntent.ToggleCreator(cindy.tasksIdentityFilterId())),
                showChannelFilter = false,
                identityOptions = people,
                viewerUserId = "u-me",
            )
        assertEquals(listOf("t3"), forMeByCindy.filteredTasks.map { it.id.value })

        // Created by me works even when viewer is absent from identityOptions.
        val createdByMeOnly =
            content.visibleContent(
                selectedFilter = null,
                presentationState =
                    TasksPresentationState.Default
                        .reduce(TasksPresentationIntent.ToggleCreator("user:u-me")),
                showChannelFilter = false,
                identityOptions = listOf(cindy, builder),
                viewerUserId = "u-me",
            )
        assertEquals(listOf("t1", "t2"), createdByMeOnly.filteredTasks.map { it.id.value })

        // Viewer id is pruned from Assignee in channel mode (covered by For me).
        val viewerAsAssignee =
            content.visibleContent(
                selectedFilter = null,
                presentationState = TasksPresentationState.Default.copy(selectedAssigneeIds = setOf("user:u-me")),
                showChannelFilter = false,
                identityOptions = people,
                viewerUserId = "u-me",
            )
        assertEquals(emptySet(), viewerAsAssignee.selectedAssigneeIds)

        // Chip labels resolve in selection order.
        val options =
            tasksIdentityComboboxOptions(
                members = people,
                viewerUserId = "u-me",
                selfLabel = null,
                unassignedLabel = "Unassigned",
            )
        assertEquals(
            listOf("Cindy", "Unassigned"),
            channelTasksSelectedOptionLabels(linkedSetOf(cindy.tasksIdentityFilterId(), TasksUnassignedAssigneeFilterId), options),
        )
    }

    private fun member(
        id: String,
        displayName: String,
        handle: String,
        kind: MemberKind,
    ): MemberProfile =
        MemberProfile(
            id = MemberId(id),
            displayName = displayName,
            handle = handle,
            kind = kind,
            presence = Presence.Active,
        )

    private fun task(
        id: String,
        status: TaskStatus,
        creator: MemberProfile,
        assignee: MemberProfile?,
    ): TaskSummary =
        TaskSummary(
            id = TaskId(id),
            title = "Task $id",
            status = status,
            assignee = assignee,
            creator = creator,
            updatedAtLabel = "2026-12-26T12:00:00Z",
        )
}
