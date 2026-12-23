package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** The session as a page of [serverId] sees it, whichever server the window has selected. */
@RaftCoreInternalApi fun StoredAuthSession.forConversationServer(serverId: String): StoredAuthSession =
    copy(
        selectedServerId = serverId,
        selectedServerSlug = servers.firstOrNull { it.id == serverId }?.slug,
        allowImplicitServerFallback = false,
    )

/**
 * The window's auth store as a conversation page of [serverId] reads it (#proj-mobile:#746). Every
 * session it returns names [serverId], so a request made with it sends that server's `X-Server-Id`
 * even while the window has another server selected. Tokens, events and every write belong to
 * [windowStore].
 */
@RaftCoreInternalApi class ConversationServerAuthSessionStore(
    private val windowStore: RaftShellAuthSessionStore,
    val serverId: String,
) : RaftAuthSessionStore by windowStore, RaftAuthSessionEventSource by windowStore {
    fun processTerminalSourceOrNull(): RaftAuthSessionTerminalSource? = windowStore.processTerminalSourceOrNull()

    override suspend fun readSession(): StoredAuthSession? =
        windowStore.readSession()?.forConversationServer(serverId)

    override suspend fun readSessionState(): RaftAuthSessionState =
        when (val state = windowStore.readSessionState()) {
            is RaftAuthSessionState.SignedIn -> RaftAuthSessionState.SignedIn(state.session.forConversationServer(serverId))
            else -> state
        }

    override suspend fun rotateTokensIfMatch(
        expectedAccessToken: String,
        expectedRefreshToken: String,
        newAccessToken: String,
        newRefreshToken: String,
    ): StoredAuthSession? =
        windowStore.rotateTokensIfMatch(
            expectedAccessToken = expectedAccessToken,
            expectedRefreshToken = expectedRefreshToken,
            newAccessToken = newAccessToken,
            newRefreshToken = newRefreshToken,
        )?.forConversationServer(serverId)

    override suspend fun rotateTokensAndClearRefreshAttemptIfMatch(
        expectedAccountId: String,
        expectedAccessToken: String,
        expectedRefreshToken: String,
        expectedAttemptId: String,
        newAccessToken: String,
        newRefreshToken: String,
    ): StoredAuthSession? =
        windowStore.rotateTokensAndClearRefreshAttemptIfMatch(
            expectedAccountId = expectedAccountId,
            expectedAccessToken = expectedAccessToken,
            expectedRefreshToken = expectedRefreshToken,
            expectedAttemptId = expectedAttemptId,
            newAccessToken = newAccessToken,
            newRefreshToken = newRefreshToken,
        )?.forConversationServer(serverId)
}

/**
 * What the pages of one server use in one window: the auth store and network client that name that
 * server, and the reply-cache identity they are admitted under.
 */
@RaftCoreInternalApi class ConversationServerBinding(
    windowStore: RaftShellAuthSessionStore,
    val serverId: String,
    networkClientFactory: (RaftAuthSessionStore) -> RaftNetworkClient,
) {
    private data class HeldSelection(val environmentId: String, val principalId: String, val generation: Long)

    private val lock = SynchronizedObject()
    private var heldSelection: HeldSelection? = null

    val authStore: RaftAuthSessionStore = ConversationServerAuthSessionStore(windowStore, serverId)
    val networkClient: RaftNetworkClient = networkClientFactory(authStore)

    /**
     * [window] as this server's pages see it. While the window has this server selected it is
     * [window] unchanged. After the window moves to another server the page keeps its own server and
     * the selection generation it had, so its sends and caches stay admitted. Null when [window] is
     * null, or when the account is no longer in this server.
     */
    fun identity(window: ThreadReplyCacheIdentitySnapshot?): ThreadReplyCacheIdentitySnapshot? {
        if (window == null) return null
        val servers = window.session.servers
        if (window.serverId != serverId && servers.isNotEmpty() && servers.none { it.id == serverId }) return null
        return synchronized(lock) {
            val held =
                heldSelection?.takeIf {
                    window.serverId != serverId &&
                        it.environmentId == window.environmentId &&
                        it.principalId == window.principalId
                }
                    ?: HeldSelection(window.environmentId, window.principalId, window.selectionGeneration)
                        .also { heldSelection = it }
            if (window.serverId == serverId) {
                window
            } else {
                window.copy(
                    session = window.session.forConversationServer(serverId),
                    serverId = serverId,
                    selectionGeneration = held.generation,
                )
            }
        }
    }
}

/** One window's [ConversationServerBinding]s, one per server. */
@RaftCoreInternalApi class ConversationServerBindings(
    private val windowStore: RaftShellAuthSessionStore,
    private val networkClientFactory: (RaftAuthSessionStore) -> RaftNetworkClient,
) {
    private val lock = SynchronizedObject()
    private val byServer = mutableMapOf<String, ConversationServerBinding>()

    fun forServer(serverId: String): ConversationServerBinding =
        synchronized(lock) {
            byServer.getOrPut(serverId) { ConversationServerBinding(windowStore, serverId, networkClientFactory) }
        }
}
