package build.raft.app

import build.raft.app.data.AgentLoungeOpenResult
import build.raft.app.data.DataResult
import build.raft.app.data.OpenDirectMessageResult
import build.raft.app.data.agentLoungeOpenFailureTraceId
import build.raft.app.model.ServerId
import build.raft.app.settings.HomeSearchEntityDestination
import build.raft.app.settings.SearchEntityResult
import build.raft.app.settings.destinationOrNull
import build.raft.app.thread.toThreadLaunchConversationIdentity
import build.raft.app.toThreadLaunchConversationIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/*
 * A person or agent in Search's results opens the DM with them, as on the web
 * (botiverse/slock staging `useSearchResultActions` `openEntityResult` / `openEntityResultInChat`:
 * `openDM(agentId)` / `openUserDM(userId)`), creating it when Home lists none. When the DM can't
 * be opened (refused, failed, no permission) the member's profile opens instead, as the web falls
 * back to the agent / person page. A member whose DM Home already lists carries that DM's identity
 * from the start ([homeSearchEntityCandidates]) and opens it without a request.
 */

/**
 * The DM opens outlive the Search that started them: the wide panel closes as a row opens.
 * Immediate, so a DM Home already lists opens in the same frame as the tap.
 */
internal val homeSearchMemberOpenScope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

/** What a person or agent result opened. */
internal enum class HomeSearchMemberOpenOutcome {
    /** Not a person or agent waiting on a DM: opened as it is (a channel, a DM, a computer). */
    Direct,

    /** The DM with them. */
    DirectMessage,

    /** Their profile: the DM could not be opened. */
    ProfileFallback,

    /** Nothing: a tap before this one is still opening the same DM (that tap opens it). */
    AlreadyOpening,
}

/** This person or agent result, opening [conversation] (their DM) instead of the profile. */
internal fun SearchEntityResult.withDirectMessage(conversation: ThreadLaunchConversationIdentity): SearchEntityResult =
    copy(threadId = conversation.threadId.value, conversationIdentity = conversation)

/**
 * Opens [entity]: a person or agent result without a DM asks [openDirectMessage] for it and opens
 * the DM, else the profile ([open] with the result as it is). [open] returns whether a page or
 * pane opened; the outcome says which, or [HomeSearchMemberOpenOutcome.AlreadyOpening].
 */
internal suspend fun openHomeSearchEntityWithDirectMessage(
    entity: SearchEntityResult,
    openDirectMessage: suspend (MemberDetailIdentity) -> DataResult<OpenDirectMessageResult>?,
    open: (SearchEntityResult) -> Boolean,
    log: (String) -> Unit = {},
): Pair<HomeSearchMemberOpenOutcome, Boolean> {
    val member =
        entity.destinationOrNull() as? HomeSearchEntityDestination.Member
            ?: return HomeSearchMemberOpenOutcome.Direct to open(entity)
    val identity = member.identity
    val result =
        openDirectMessage(identity) ?: run {
            log("search_member_dm_open_pending kind=${identity.kind} memberId=${identity.memberId.value}")
            return HomeSearchMemberOpenOutcome.AlreadyOpening to false
        }
    if (result is DataResult.Content) {
        val conversation = result.data.conversation.toThreadLaunchConversationIdentity()
        log("search_member_dm_open kind=${identity.kind} memberId=${identity.memberId.value} threadId=${conversation.threadId.value}")
        return HomeSearchMemberOpenOutcome.DirectMessage to open(entity.withDirectMessage(conversation))
    }
    val reason =
        when (result) {
            is DataResult.Empty -> "empty"
            is DataResult.Error -> "error code=${result.error.code} traceId=${result.error.traceId.orEmpty()}"
            is DataResult.NoPermission -> "no_permission code=${result.blocker.code}"
            is DataResult.Content -> "content"
        }
    log("search_member_dm_open_fallback_profile kind=${identity.kind} memberId=${identity.memberId.value} reason=$reason")
    return HomeSearchMemberOpenOutcome.ProfileFallback to open(entity)
}

/** What an Agent Lounge search result opened (`botiverse/slock #18125`). */
internal enum class HomeSearchAgentLoungeOpenOutcome {
    /** Not an Agent Lounge row: opened directly as-is. */
    Direct,

    /** `POST /agents/:id/lounge` succeeded and opened the Lounge conversation. */
    Opened,

    /** `POST /agents/:id/lounge` failed: toasted and stayed on the current view. */
    Failed,

    /** A prior tap on the same agent's Lounge is still in flight. */
    AlreadyOpening,
}

private val homeSearchLoungeOpenMutex = Mutex()
private val homeSearchOpeningLounges = HashSet<String>()

/**
 * Opens an Agent Lounge row from Search / ⌘K (`botiverse/slock #18125` `useSearchResultActions`):
 * resolves (creating on first open) via `POST /agents/:id/lounge`, updates the row with the
 * resolved conversation identity, and opens it through [open]. A failure invokes [onError] with
 * its trace id and stays put. Single-flight per `(serverId, agentId)`.
 */
internal suspend fun openHomeSearchEntityWithAgentLounge(
    entity: SearchEntityResult,
    openLounge: suspend (serverId: ServerId, agentId: String, agentName: String?) -> DataResult<AgentLoungeOpenResult>,
    open: (SearchEntityResult) -> Boolean,
    onError: (traceId: String?) -> Unit = {},
    log: (String) -> Unit = {},
): Triple<HomeSearchAgentLoungeOpenOutcome, Boolean, SearchEntityResult> {
    val lounge =
        entity.destinationOrNull() as? HomeSearchEntityDestination.AgentLounge
            ?: return Triple(HomeSearchAgentLoungeOpenOutcome.Direct, open(entity), entity)
    val key = "${lounge.serverId.value}:${lounge.agentId}"
    val acquired = homeSearchLoungeOpenMutex.withLock { homeSearchOpeningLounges.add(key) }
    if (!acquired) {
        log("search_agent_lounge_open_pending agentId=${lounge.agentId}")
        return Triple(HomeSearchAgentLoungeOpenOutcome.AlreadyOpening, false, entity)
    }
    try {
        val result = openLounge(lounge.serverId, lounge.agentId, lounge.agentName)
        if (result is DataResult.Content) {
            val conversation = result.data.conversationIdentity()
            val resolved = entity.withDirectMessage(conversation)
            log("search_agent_lounge_open agentId=${lounge.agentId} channelId=${result.data.channel.channelId.value}")
            return Triple(HomeSearchAgentLoungeOpenOutcome.Opened, open(resolved), resolved)
        }
        val traceId = result.agentLoungeOpenFailureTraceId()
        val reason =
            when (result) {
                is DataResult.Empty -> "empty"
                is DataResult.Error -> "error code=${result.error.code} traceId=${result.error.traceId.orEmpty()}"
                is DataResult.NoPermission -> "no_permission code=${result.blocker.code}"
                is DataResult.Content -> "content"
            }
        log("search_agent_lounge_open_failed agentId=${lounge.agentId} reason=$reason")
        onError(traceId)
        return Triple(HomeSearchAgentLoungeOpenOutcome.Failed, false, entity)
    } finally {
        withContext(NonCancellable) {
            homeSearchLoungeOpenMutex.withLock { homeSearchOpeningLounges.remove(key) }
        }
    }
}
