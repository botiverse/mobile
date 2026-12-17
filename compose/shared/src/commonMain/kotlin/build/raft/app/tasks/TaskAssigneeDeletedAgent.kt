package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import build.raft.app.data.ResolvedActor
import build.raft.app.members.LocalRaftJointActorSurface
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.rememberRaftJointActor
import build.raft.app.members.rememberRaftMemberAvatarResolver
import build.raft.app.members.rememberRaftMemberIsDeletedAgent
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberKind
import build.raft.app.model.TaskSummary
import build.raft.app.resources.Res
import build.raft.app.resources.stringResource
import build.raft.app.resources.tasks_assignee_deleted_agent
import build.raft.designsystem.components.raftGrayscale
import build.raft.designsystem.tokens.RaftOpacity

/**
 * Greyed + dimmed styling for a deleted agent's avatar (web `DELETED_AGENT_AVATAR_CLASS`
 * `grayscale opacity-dimmed`, `slock#19382` / `#triage:#900`).
 */
internal fun Modifier.raftDeletedAgentAvatar(): Modifier =
    raftGrayscale(alpha = RaftOpacity.Dimmed)

/**
 * Pure check for whether a task's assignee is a deleted agent (web `taskAssigneeDeletedAgent.ts`,
 * `slock#19382`). A done or closed task keeps the agent it was completed under after the agent is
 * deleted (`slock#19373`), and the server still names it by its old handle: the local server's
 * agent directory (from `GET /api/agents` `deletedAt`, incremental sync, or in-process delete) or
 * `POST /api/actors/resolve` (for another server's agent on a joint channel) knows it is gone.
 */
internal fun isTaskAssigneeDeletedAgent(
    assigneeKind: MemberKind?,
    carriedDeletedAt: String? = null,
    jointActorDeletedAt: String? = null,
    inDeletedDirectory: Boolean = false,
): Boolean =
    assigneeKind == MemberKind.Agent && (
        inDeletedDirectory ||
            !carriedDeletedAt.isNullOrBlank() ||
            !jointActorDeletedAt.isNullOrBlank()
    )

/**
 * Reactive check for whether a task's assignee is a deleted agent across local directory state,
 * carried profile fields, and joint-channel `POST /api/actors/resolve` identity.
 */
@Composable
internal fun rememberTaskAssigneeIsDeletedAgent(
    assigneeKind: MemberKind?,
    assigneeId: String?,
    memberAvatarResolver: RaftMemberAvatarResolver,
    carriedDeletedAt: String? = null,
    jointActor: ResolvedActor? = null,
): Boolean {
    if (assigneeKind != MemberKind.Agent) return false
    val inDeletedDirectory =
        rememberRaftMemberIsDeletedAgent(
            memberAvatarResolver = memberAvatarResolver,
            kind = assigneeKind,
            memberId = assigneeId,
        )
    return isTaskAssigneeDeletedAgent(
        assigneeKind = assigneeKind,
        carriedDeletedAt = carriedDeletedAt,
        jointActorDeletedAt = jointActor?.deletedAt,
        inDeletedDirectory = inDeletedDirectory,
    )
}

/**
 * Resolves the task assignee's visible name (web `TaskAssignee.tsx` + `slock#19382`):
 * 1. Viewer reads "You" (human only).
 * 2. Deleted agent reads localized "Deleted agent" (never its old handle/displayName).
 * 3. Joint-channel resolved actor displayName / name when absent from this server's rosters.
 * 4. Task's fallback assignee name.
 */
internal fun resolveTaskAssigneeDisplayName(
    assigneeIsViewer: Boolean,
    viewerLabel: String,
    isDeletedAgent: Boolean,
    deletedAgentLabel: String,
    assigneeName: String?,
    jointActor: ResolvedActor?,
): String {
    if (assigneeIsViewer) return viewerLabel
    if (isDeletedAgent) return deletedAgentLabel
    val actorName =
        jointActor?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: jointActor?.name?.trim()?.takeIf { it.isNotEmpty() }
    return actorName ?: assigneeName.orEmpty()
}

/**
 * Resolves a task's assignee label for legacy/chip surfaces that display `"@<name>"` for an active
 * assignee and localized `"Deleted agent"` (never `"@handle"`) for a deleted agent (`slock#19382`).
 * Returns null when unassigned or when no visible name is available.
 */
@Composable
internal fun rememberTaskAssigneeChipOrLegacyLabel(
    task: TaskSummary,
    fallbackName: String?,
    serverId: String? = null,
    memberAvatarResolver: RaftMemberAvatarResolver? = null,
): String? {
    val assignee = task.assignee ?: return null
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val baseResolver = memberAvatarResolver ?: rememberRaftMemberAvatarResolver(cleanServerId)
    val onJointChannel =
        parseConversationKindOrNull(task.channelType) == ConversationKind.Joint ||
            baseResolver.jointSurface ||
            LocalRaftJointActorSurface.current
    val resolver = remember(baseResolver, onJointChannel) { baseResolver.forJointSurface(onJointChannel) }
    val jointActor =
        rememberRaftJointActor(
            memberAvatarResolver = resolver,
            kind = assignee.kind,
            memberId = assignee.id.value,
            enabled = onJointChannel,
        )
    val deletedAgent =
        rememberTaskAssigneeIsDeletedAgent(
            assigneeKind = assignee.kind,
            assigneeId = assignee.id.value,
            memberAvatarResolver = resolver,
            carriedDeletedAt = assignee.agentDeletedAt,
            jointActor = jointActor,
        )
    if (deletedAgent) return stringResource(Res.string.tasks_assignee_deleted_agent)
    val resolvedName =
        jointActor?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: jointActor?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackName?.trim()?.takeIf { it.isNotEmpty() }
    return resolvedName?.let { "@$it" }
}
