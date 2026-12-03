package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.data.AGENT_LOUNGE_FEATURE_FLAG_KEY
import build.raft.app.data.ForwardMessageTarget
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.ForwardMessageTargetRepository
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId

/**
 * The message Forward picker's "Threads & tasks" group (slock #12621 `useForwardConversationTargets`
 * @ b088f8467e): fetched once as the picker opens. One [load] per picker session reaches the
 * repository; the same session asking again (a recomposition, a keystroke, a retry, the note step
 * and back) gets the answer it already has. A new open is a new session and asks once more.
 * External share never builds one (web's Artifact host offers no conversations either).
 */
internal class ThreadForwardConversationTargetsLoader(
    private val repository: ForwardMessageTargetRepository
) {
    private var loadedSession: RaftForwardPickerSessionKey? = null
    private var loadedTargets: List<ForwardMessageTarget> = emptyList()

    suspend fun load(
        sessionKey: RaftForwardPickerSessionKey,
        serverId: ServerId,
        currentChannelId: ChannelId?
    ): List<ForwardMessageTarget> {
        if (loadedSession == sessionKey) return loadedTargets
        val targets = repository.conversationTargets(serverId, currentChannelId)
        loadedSession = sessionKey
        loadedTargets = targets
        return targets
    }
}

/**
 * web `ForwardComposerDialog`: `currentChannelId` is sent when the source is a thread-typed channel,
 * which in the web store is a reply thread or a task discussion. Here: the reply thread's or the
 * task conversation's own channel id (never its parent); null from a channel or a DM.
 */
internal fun RaftThreadScreenPayload.threadForwardConversationCurrentChannelId(): ChannelId? {
    if (surfaceKind != RaftThreadSurfaceKind.ReplyThread && !isTaskConversationSurface()) return null
    return (sourceThreadId?.trim()?.takeIf { it.isNotBlank() }
        ?: streamChannelId?.trim()?.takeIf { it.isNotBlank() })
        ?.let(::ChannelId)
}

/**
 * The group rows the picker shows: the server's `current` row (first) may be the source conversation
 * itself; any other row that is the source is left out, like Recent and search rows are.
 */
internal fun List<ForwardMessageTarget>.threadForwardConversationPickerTargets(
    sourceServerId: ServerId?,
    sourceChannelId: ChannelId?
): List<ForwardMessageTarget> =
    filterIndexed { index, target ->
        (index == 0 && target.current) ||
            sourceServerId == null ||
            sourceChannelId == null ||
            target.serverId != sourceServerId ||
            target.channelId != sourceChannelId
    }.mapIndexed { index, target -> if (index > 0 && target.current) target.copy(current = false) else target }

/**
 * The Agent Lounge flag for a forward / share picker's repository, read when the picker loads (an
 * unresolved flag is off: the rows as before). The person's role is the repository's to check.
 */
internal val RaftForwardAgentLoungeFlag: (ServerId) -> Boolean = { serverId ->
    RaftSharedStoreRegistry.currentOrNull()?.serverFeatureFlags?.isEnabled(serverId, AGENT_LOUNGE_FEATURE_FLAG_KEY) == true
}

/** Cached server directory for Forward's unresolved Lounge eligibility check (never fetches). */
internal val RaftForwardCachedServerMembers: (ServerId) -> List<MemberProfile> = { serverId ->
    RaftSharedStoreRegistry.currentOrNull()?.serverMembersStore?.currentServerMembers(serverId).orEmpty()
}

/** Known deleted agent ids in a server so Forward search never synthesizes their Lounge. */
internal val RaftForwardDeletedAgentIds: (ServerId) -> Set<String> = { serverId ->
    RaftSharedStoreRegistry.currentOrNull()?.serverMembersStore?.deletedAgentIds(serverId).orEmpty()
}
