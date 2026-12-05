package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.ConversationOpenSourceMessageIdentity
import build.raft.app.HomeMessageOpenRequest
import build.raft.app.resolveOpenRequest
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Identity-only navigation request owned by one AppShell/window scope.
 *
 * Android (or another host) chooses the target window before AppShell starts. Once the page is
 * attached, the request lives here instead of in a composable-local remembered value, so an
 * Activity recreation cannot replay an already dispatched route.
 */
@RaftCoreInternalApi data class WindowNavigationIntent(
    val serverId: String,
    val sourceIdentity: ConversationOpenSourceMessageIdentity,
    val source: String,
    val launchId: String? = null
) {
    val key: String =
        listOf(
            serverId,
            source,
            sourceIdentity.source.name,
            sourceIdentity.threadChannelId.orEmpty(),
            sourceIdentity.channelId.orEmpty(),
            sourceIdentity.parentChannelId.orEmpty(),
            sourceIdentity.parentMessageId.orEmpty(),
            sourceIdentity.messageId.orEmpty()
        ).let { base ->
            if (launchId.isNullOrBlank()) base else base + launchId
        }.joinToString("|")

    init {
        require(serverId.isNotBlank()) { "Window navigation requires a server id" }
        require(source.isNotBlank()) { "Window navigation requires a source" }
    }
}

/** Canonical, server-qualified readiness supplied by the AppShell integration. */
@RaftCoreInternalApi data class WindowNavigationReadiness(
    val knownServerIds: Set<String> = emptySet(),
    val canonicalServerId: String? = null,
    val homeSnapshotServerId: String? = null,
    val homeSessionServerId: String? = null,
    val conversationDirectory: SharedConversationDirectoryState = SharedConversationDirectoryState()
)

/**
 * The #599 predicate in coordinator form. A target route is not consumable until both the
 * canonical shell session and Home's own session/snapshot projection identify the same server.
 */
@RaftCoreInternalApi fun windowNavigationHomeReady(
    targetServerId: String,
    canonicalServerId: String?,
    homeSnapshotServerId: String?,
    homeSessionServerId: String?
): Boolean =
    targetServerId.isNotBlank() &&
        canonicalServerId == targetServerId &&
        homeSnapshotServerId == targetServerId &&
        homeSessionServerId == targetServerId

@RaftCoreInternalApi sealed interface WindowNavigationAction {
    val intent: WindowNavigationIntent

    data class ActivateServer(override val intent: WindowNavigationIntent) : WindowNavigationAction

    data class EnsureHome(override val intent: WindowNavigationIntent) : WindowNavigationAction

    data class OpenConversation(
        override val intent: WindowNavigationIntent,
        val request: HomeMessageOpenRequest,
        val switchedServer: Boolean = false,
    ) : WindowNavigationAction

    data class Reject(
        override val intent: WindowNavigationIntent,
        val reason: String,
        val switchedServer: Boolean = false,
    ) : WindowNavigationAction
}

/**
 * Per-window navigation queue.
 *
 * All state is intentionally keyed by [RaftShellStoreScope] by the provider. The coordinator
 * owns exactly-once deduplication and staging; the UI only executes its returned platform-neutral
 * actions. A terminal request remains recorded until its shell scope is released, preventing an
 * Activity recreation or duplicate PendingIntent from opening the route twice.
 */
@RaftCoreInternalApi class SharedWindowNavigationCoordinator {
    private val lock = SynchronizedObject()
    private val requests = linkedMapOf<String, RequestState>()
    private var released = false
    private val _stateVersion = MutableStateFlow(0)
    val stateVersion: StateFlow<Int> = _stateVersion.asStateFlow()

    val requestCount: Int
        get() = synchronized(lock) { requests.size }

    /** Cheap O(1) check whether any non-terminal navigation request is waiting to advance. */
    fun hasPendingRequest(): Boolean = synchronized(lock) {
        !released && requests.values.any { !it.stage.terminal }
    }

    fun enqueue(intent: WindowNavigationIntent): Boolean = synchronized(lock) {
        if (released) return false
        if (requests.containsKey(intent.key)) {
            false
        } else {
            // A newer explicit navigation supersedes any older request that never resolved,
            // preventing an unresolvable/stalled route from head-of-line blocking future taps.
            for (existing in requests.values) {
                if (!existing.stage.terminal) {
                    existing.stage = RequestStage.Superseded
                }
            }
            requests[intent.key] = RequestState(intent = intent)
            _stateVersion.value += 1
            true
        }
    }

    /**
     * True when the next non-terminal queued request is immediately resolvable as a
     * [WindowNavigationAction.OpenConversation] against [readiness].
     *
     * Used by wide default landing to yield while an incoming notification/shortcut/deep-link open
     * is about to claim the detail pane, without ever stalling on an unresolvable (`Pending`) route.
     */
    fun hasReadyOpenRequest(readiness: WindowNavigationReadiness): Boolean = synchronized(lock) {
        if (released) return false
        val state = requests.values.firstOrNull { !it.stage.terminal } ?: return false
        val intent = state.intent
        if (intent.sourceIdentity.lookupIds().isEmpty()) return false
        if (readiness.knownServerIds.isNotEmpty() && intent.serverId !in readiness.knownServerIds) return false
        val canonicalServerId = readiness.canonicalServerId ?: return false
        if (canonicalServerId != intent.serverId) return false
        if (
            !windowNavigationHomeReady(
                targetServerId = intent.serverId,
                canonicalServerId = canonicalServerId,
                homeSnapshotServerId = readiness.homeSnapshotServerId,
                homeSessionServerId = readiness.homeSessionServerId
            )
        ) {
            return false
        }
        resolveOpenRequest(
            serverId = intent.serverId,
            sourceMessageIdentity = intent.sourceIdentity,
            conversationDirectory = readiness.conversationDirectory
        ) is build.raft.app.ConversationOpenResolution.Resolved
    }

    /**
     * Advances at most one request. Returned actions are already marked dispatched while holding
     * the lock, so repeated recompositions cannot issue another activation, Home start, or open.
     */
    fun advance(readiness: WindowNavigationReadiness): WindowNavigationAction? = synchronized(lock) {
        if (released) return null
        val state = requests.values.firstOrNull { !it.stage.terminal } ?: return null
        val intent = state.intent

        if (intent.sourceIdentity.lookupIds().isEmpty()) {
            state.stage = RequestStage.Rejected
            _stateVersion.value += 1
            return WindowNavigationAction.Reject(intent, "conversation_identity_missing")
        }

        if (readiness.knownServerIds.isNotEmpty() && intent.serverId !in readiness.knownServerIds) {
            state.stage = RequestStage.Rejected
            _stateVersion.value += 1
            return WindowNavigationAction.Reject(intent, "server_unavailable")
        }

        val canonicalServerId = readiness.canonicalServerId
        if (canonicalServerId == null) {
            return null
        }
        if (canonicalServerId != intent.serverId) {
            if (state.activationRequested) return null
            state.activationRequested = true
            _stateVersion.value += 1
            return WindowNavigationAction.ActivateServer(intent)
        }

        if (
            !windowNavigationHomeReady(
                targetServerId = intent.serverId,
                canonicalServerId = canonicalServerId,
                homeSnapshotServerId = readiness.homeSnapshotServerId,
                homeSessionServerId = readiness.homeSessionServerId
            )
        ) {
            if (state.homeStartRequested) return null
            state.homeStartRequested = true
            _stateVersion.value += 1
            return WindowNavigationAction.EnsureHome(intent)
        }

        return when (
            val resolution =
                resolveOpenRequest(
                    serverId = intent.serverId,
                    sourceMessageIdentity = intent.sourceIdentity,
                    conversationDirectory = readiness.conversationDirectory
                )
        ) {
            is build.raft.app.ConversationOpenResolution.Resolved -> {
                state.stage = RequestStage.Opened
                _stateVersion.value += 1
                WindowNavigationAction.OpenConversation(
                    intent = intent,
                    request = resolution.request,
                    switchedServer = state.activationRequested,
                )
            }
            // Directory snapshots can lag a ready Home/server projection. Keep this request
            // pending and let the next directory emission retry rather than irreversibly
            // consuming a route that can become resolvable moments later.
            is build.raft.app.ConversationOpenResolution.Pending -> null
        }
    }

    /** Records a failed host-level select-server operation as terminal exactly once. */
    fun rejectActivation(intentKey: String, reason: String): WindowNavigationAction.Reject? = synchronized(lock) {
        if (released) return null
        val state = requests[intentKey] ?: return null
        if (state.stage.terminal) return null
        state.stage = RequestStage.Rejected
        _stateVersion.value += 1
        WindowNavigationAction.Reject(state.intent, reason, switchedServer = false)
    }

    /**
     * Releases this coordinator permanently. The provider creates a fresh instance for a later
     * shell with the same id, while any late coroutine holding this old instance becomes inert.
     */
    fun clear() = synchronized(lock) {
        released = true
        requests.clear()
        _stateVersion.value += 1
    }

    private data class RequestState(
        val intent: WindowNavigationIntent,
        var activationRequested: Boolean = false,
        var homeStartRequested: Boolean = false,
        var stage: RequestStage = RequestStage.Pending
    )

    private enum class RequestStage(val terminal: Boolean) {
        Pending(false),
        Opened(true),
        Rejected(true),
        Superseded(true),
    }
}
