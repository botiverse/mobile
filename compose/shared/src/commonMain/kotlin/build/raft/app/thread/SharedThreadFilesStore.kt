package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.data.ConversationArtifact
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.RaftConversationArtifactsApi
import build.raft.app.data.RaftFreshnessEvent
import build.raft.app.data.RaftFreshnessGate
import build.raft.app.data.RaftFreshnessSignal
import build.raft.app.data.loadConversationArtifacts
import build.raft.app.data.raftForegroundGateNowMillis
import build.raft.app.data.realtime.RaftRealtimeConnectionCauses
import build.raft.app.data.ScreenError
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.get
import build.raft.app.reduce
import build.raft.app.thread.reduce
import build.raft.app.traceId
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class SharedThreadFilesState(
    val basePayload: RaftThreadScreenPayload = RaftThreadScreenPayload(),
    val payload: RaftThreadFilesPayload = RaftThreadFilesPayload(),
    val requestInFlight: Boolean = false,
    /** False until an authoritative channel-files fetch has completed for the current route. */
    val initialFetchCompleted: Boolean = false,
    /** A pull-to-refresh is reloading the first page while the loaded list stays on screen. */
    val refreshing: Boolean = false,
    /** The conversation's Artifacts, at the head of the list (workspace_artifacts_v0; web #11580). */
    val artifacts: ThreadFilesArtifactsState = ThreadFilesArtifactsState()
)

/**
 * The Artifacts whose home is this conversation (`GET /api/artifacts/conversations/:id`): the first
 * page, then one more a tap on Show More ([nextCursor] non-null while there are more, as the web).
 * Not read (flag off, no server): none. A failed first page shows none and the files as ever; a
 * failed reload keeps the rows shown; a failed next page keeps its cursor to try again.
 */
internal data class ThreadFilesArtifactsState(
    val items: List<ConversationArtifact> = emptyList(),
    val nextCursor: String? = null,
    /** The first page is on its way and nothing is shown yet. */
    val loading: Boolean = false,
    val loadingMore: Boolean = false
)

/** Where the Files tab reads Artifacts: the reader's server, with the flag on. */
internal data class ThreadFilesArtifactsScope(val serverId: String)

internal sealed interface SharedThreadFilesIntent {
    /** [artifacts]: read the conversation's Artifacts there; null (the flag off) shows none. */
    data class Start(
        val basePayload: RaftThreadScreenPayload,
        val artifacts: ThreadFilesArtifactsScope? = null
    ) : SharedThreadFilesIntent

    data class Refresh(val reason: String = "refresh") : SharedThreadFilesIntent

    /**
     * Pull-to-refresh: reload the first page and keep the loaded list on screen (a failure keeps
     * it too, with the error on the load-more row). Single-flight: ignored while a request runs.
     */
    data object PullRefresh : SharedThreadFilesIntent
    data class LoadMore(val reason: String = "load_more") : SharedThreadFilesIntent

    /** Show More under the Artifacts: their next page. */
    data object LoadMoreArtifacts : SharedThreadFilesIntent

    /** Register a UI observer for store-owned [RaftFreshnessSignal] catch-up (#proj-mobile:#500). */
    data class ObserveFreshness(
        val token: Any,
        val serverId: String?,
        val visible: Boolean,
    ) : SharedThreadFilesIntent

    /** Unregister [token] from store-owned freshness observation. */
    data class StopObservingFreshness(val token: Any) : SharedThreadFilesIntent
}

internal class SharedThreadFilesStore(
    private val dataSource: SharedThreadDataSource,
    private val scope: CoroutineScope,
    private val diagnosticsLogger: ((String) -> Unit)? = null,
    /** Null: this tab never lists Artifacts. */
    private val artifactsApi: RaftConversationArtifactsApi? = null,
    private val freshness: Flow<RaftFreshnessEvent> = RaftFreshnessSignal.events,
    private val monotonicNowMillis: () -> Long = ::raftForegroundGateNowMillis,
    private val liveConnectionToken: (serverId: String) -> Long? = RaftRealtimeConnectionCauses::liveConnectionToken,
) {
    private data class FreshnessObserver(
        val serverId: String?,
        val visible: Boolean,
    )

    private val _state = MutableStateFlow(SharedThreadFilesState())
    val state: StateFlow<SharedThreadFilesState> = _state.asStateFlow()
    private var requestJob: Job? = null
    private var requestJobIsFirstPage: Boolean = false
    private var requestGeneration: Long = 0L
    private var artifactsJob: Job? = null
    private var artifactsScope: ThreadFilesArtifactsScope? = null

    /** Bumped whenever the Artifacts shown are replaced or dropped: an older answer is ignored. */
    private var artifactsGeneration = 0

    private val freshnessObservers = mutableMapOf<Any, FreshnessObserver>()
    private var freshnessObserveJob: Job? = null
    private var freshnessObservedServerId: String? = null
    private var activeFreshnessToken: Long? = null
    private val freshnessGate =
        RaftFreshnessGate(
            nowMillis = monotonicNowMillis,
            trackOutcome = true,
            // Channel Files has no realtime push events: a foreground return while the socket
            // stayed up still catches up once past the 10 s coalesce window.
            connectedForegroundSkipMillis = 0L,
            liveConnectionToken = liveConnectionToken,
        )

    fun dispatch(intent: SharedThreadFilesIntent) {
        when (intent) {
            is SharedThreadFilesIntent.Start -> start(intent.basePayload, intent.artifacts)
            is SharedThreadFilesIntent.Refresh -> {
                requestJob?.cancel()
                requestJob = null
                resetInFlightFlag()
                val hasCachedItems = _state.value.payload.items.isNotEmpty()
                launchFetch(
                    reason = intent.reason,
                    cursor = null,
                    keepContent = hasCachedItems,
                    showRefreshing = false,
                    priority = DataRequestPriority.Visible,
                    silent = false,
                    forFreshness = false,
                )
                loadArtifactsFirstPage(silent = false, priority = DataRequestPriority.Visible)
            }
            SharedThreadFilesIntent.PullRefresh -> {
                val current = _state.value
                if (current.requestInFlight || requestJob?.isActive == true || current.payload.loadingMore) {
                    diagnosticsLogger?.invoke("thread_files_pull_refresh_skip reason=in_flight")
                    return
                }
                if (
                    launchFetch(
                        reason = "pull_refresh",
                        cursor = null,
                        keepContent = true,
                        showRefreshing = true,
                        priority = DataRequestPriority.Visible,
                        silent = false,
                        forFreshness = false,
                    )
                ) {
                    loadArtifactsFirstPage(silent = false, priority = DataRequestPriority.Visible)
                }
            }
            is SharedThreadFilesIntent.LoadMore -> {
                val cursor = _state.value.payload.nextCursor?.takeIf { it.isNotBlank() } ?: return
                if (!_state.value.payload.hasMore) return
                launchFetch(
                    reason = intent.reason,
                    cursor = cursor,
                    keepContent = false,
                    showRefreshing = false,
                    priority = DataRequestPriority.Visible,
                    silent = false,
                    forFreshness = false,
                )
            }
            SharedThreadFilesIntent.LoadMoreArtifacts -> loadMoreArtifacts()
            is SharedThreadFilesIntent.ObserveFreshness ->
                observeFreshness(intent.token, intent.serverId, intent.visible)
            is SharedThreadFilesIntent.StopObservingFreshness ->
                stopObservingFreshness(intent.token)
        }
    }

    fun clear() {
        requestJob?.cancel()
        requestJob = null
        requestJobIsFirstPage = false
        resetInFlightFlag()
        freshnessObserveJob?.cancel()
        freshnessObserveJob = null
        freshnessObservers.clear()
        freshnessObservedServerId = null
        activeFreshnessToken = null
        freshnessGate.reset()
        dropArtifactsRequest()
        if (_state.value.artifacts.loading || _state.value.artifacts.loadingMore) {
            reduce(_state.value.copy(artifacts = _state.value.artifacts.copy(loading = false, loadingMore = false)))
        }
    }

    private fun observeFreshness(token: Any, serverId: String?, visible: Boolean) {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        freshnessObservers[token] = FreshnessObserver(serverId = cleanServerId, visible = visible)
        val (effectiveServerId, effectiveVisible) = resolveFreshnessScope()
        if (effectiveServerId != freshnessObservedServerId) {
            freshnessObservedServerId = effectiveServerId
            activeFreshnessToken = null
            freshnessGate.reset()
        }
        if (freshnessObserveJob == null && freshnessObservers.isNotEmpty()) {
            freshnessObserveJob =
                scope.launch {
                    freshness.collect { event ->
                        onFreshnessEvent(event)
                    }
                }
        }
        if (effectiveVisible && canRunFreshnessCatchUp()) {
            freshnessGate.onVisibilityChanged(visible = true, serverId = effectiveServerId)?.let {
                launchFreshnessCatchUp()
            }
        }
    }

    private fun stopObservingFreshness(token: Any) {
        freshnessObservers.remove(token)
        if (freshnessObservers.isEmpty()) {
            freshnessObserveJob?.cancel()
            freshnessObserveJob = null
            freshnessObservedServerId = null
            activeFreshnessToken = null
            freshnessGate.reset()
        } else {
            val (effectiveServerId, _) = resolveFreshnessScope()
            if (effectiveServerId != freshnessObservedServerId) {
                freshnessObservedServerId = effectiveServerId
                activeFreshnessToken = null
                freshnessGate.reset()
            }
        }
    }

    private fun resolveFreshnessScope(): Pair<String?, Boolean> {
        val visibleObserver = freshnessObservers.values.firstOrNull { it.visible }
        if (visibleObserver != null) {
            val serverId = visibleObserver.serverId ?: freshnessObservers.values.firstOrNull { it.serverId != null }?.serverId
            return serverId to true
        }
        val anyServerId = freshnessObservers.values.firstOrNull { it.serverId != null }?.serverId
        return anyServerId to false
    }

    private fun canRunFreshnessCatchUp(): Boolean {
        val current = _state.value
        return current.basePayload.threadFilesConversationId() != null &&
            current.initialFetchCompleted &&
            current.payload.status != "loading"
    }

    private fun onFreshnessEvent(event: RaftFreshnessEvent) {
        if (!canRunFreshnessCatchUp()) return
        val (effectiveServerId, effectiveVisible) = resolveFreshnessScope()
        if (freshnessGate.onEvent(event, effectiveServerId, visible = effectiveVisible) != null) {
            launchFreshnessCatchUp()
        }
    }

    private fun launchFreshnessCatchUp() {
        val current = _state.value
        if (requestJob?.isActive == true && requestJobIsFirstPage) {
            activeFreshnessToken = requestGeneration
            return
        }
        if (requestJob?.isActive == true && !requestJobIsFirstPage) {
            requestJob?.cancel()
            requestJob = null
            requestJobIsFirstPage = false
            resetInFlightFlag()
        } else if (current.requestInFlight || current.payload.loadingMore) {
            freshnessGate.onCatchUpCompleted(succeeded = false, visible = false)
            return
        }
        val launched =
            launchFetch(
                reason = "freshness",
                cursor = null,
                keepContent = true,
                showRefreshing = false,
                priority = DataRequestPriority.Background,
                silent = true,
                forFreshness = true,
            )
        if (!launched) {
            freshnessGate.onCatchUpCompleted(succeeded = false, visible = false)
            return
        }
        loadArtifactsFirstPage(silent = true, priority = DataRequestPriority.Background)
    }

    private fun completeFreshness(
        token: Long,
        succeeded: Boolean,
        cancelled: Boolean,
    ) {
        if (activeFreshnessToken != token) return
        activeFreshnessToken = null
        if (freshnessObservers.isEmpty()) {
            freshnessGate.reset()
            return
        }
        val (_, effectiveVisible) = resolveFreshnessScope()
        val canFollowUp = !cancelled && effectiveVisible && canRunFreshnessCatchUp()
        val followUp =
            freshnessGate.onCatchUpCompleted(
                succeeded = if (cancelled) false else succeeded,
                visible = canFollowUp,
            )
        if (followUp != null) {
            launchFreshnessCatchUp()
        }
    }

    private fun start(basePayload: RaftThreadScreenPayload, artifacts: ThreadFilesArtifactsScope?) {
        val current = _state.value
        val nextRouteKey = basePayload.threadFilesRouteKey()
        val currentRouteKey = current.basePayload.threadFilesRouteKey()
        val routeChanged = nextRouteKey != currentRouteKey
        if (routeChanged) {
            requestJob?.cancel()
            requestJob = null
            requestJobIsFirstPage = false
            activeFreshnessToken = null
            freshnessGate.reset()
        }
        val nextPayload =
            when {
                routeChanged -> basePayload.initialThreadFilesRoutePayload()
                !current.initialFetchCompleted && current.payload.items.isEmpty() ->
                    basePayload.initialThreadFilesRoutePayload().copy(
                        instanceId = current.payload.instanceId.ifBlank { basePayload.instanceId }
                    )
                else -> current.payload.copy(instanceId = current.payload.instanceId.ifBlank { basePayload.instanceId })
            }
        val artifactsChanged = routeChanged || artifacts != artifactsScope
        artifactsScope = artifacts.takeIf { artifactsApi != null }
        if (artifactsChanged) dropArtifactsRequest()
        reduce(
            SharedThreadFilesState(
                basePayload = basePayload,
                payload = nextPayload,
                requestInFlight = if (routeChanged) false else current.requestInFlight,
                initialFetchCompleted = if (routeChanged) false else current.initialFetchCompleted,
                refreshing = if (routeChanged) false else current.refreshing,
                artifacts = if (artifactsChanged) ThreadFilesArtifactsState() else current.artifacts
            )
        )
        // The flag turned on (or another server) for a list already read: its Artifacts now.
        if (artifactsChanged && !routeChanged && current.initialFetchCompleted && nextPayload.status != "loading") {
            loadArtifactsFirstPage(silent = false, priority = DataRequestPriority.Visible)
        }
        diagnosticsLogger?.invoke(
            "thread_files_start threadId=${basePayload.sourceThreadId.orEmpty()} " +
                "routeChanged=$routeChanged status=${nextPayload.status} items=${nextPayload.items.size}"
        )
    }

    private fun launchFetch(
        reason: String,
        cursor: String?,
        keepContent: Boolean,
        showRefreshing: Boolean,
        priority: DataRequestPriority,
        silent: Boolean,
        forFreshness: Boolean,
    ): Boolean {
        val current = _state.value
        if (current.requestInFlight || requestJob?.isActive == true || (cursor != null && current.payload.loadingMore)) {
            return false
        }
        val token = ++requestGeneration
        requestJobIsFirstPage = cursor == null
        if (cursor == null && (forFreshness || freshnessObservers.isNotEmpty())) {
            if (!forFreshness && !freshnessGate.isInFlight()) {
                val (effectiveServerId, _) = resolveFreshnessScope()
                freshnessGate.onExternalCatchUpStarted(effectiveServerId)
            }
            activeFreshnessToken = token
        }
        requestJob =
            scope.launch {
                fetch(
                    token = token,
                    reason = reason,
                    cursor = cursor,
                    keepContent = keepContent,
                    showRefreshing = showRefreshing,
                    priority = priority,
                    silent = silent,
                )
            }
        return true
    }

    private suspend fun fetch(
        token: Long,
        reason: String,
        cursor: String?,
        keepContent: Boolean = false,
        showRefreshing: Boolean = false,
        priority: DataRequestPriority = DataRequestPriority.Visible,
        silent: Boolean = false,
    ) {
        var succeeded = false
        var cancelled = false
        try {
            val current = _state.value
            if (current.requestInFlight || (cursor != null && current.payload.loadingMore)) return
            val basePayload = current.basePayload
            val routeKey = basePayload.threadFilesRouteKey()
            val refreshInPlace =
                keepContent && cursor == null && (silent || (current.payload.status == "content" && current.payload.items.isNotEmpty()))
            val loadingPayload =
                when {
                    cursor != null ->
                        current.payload.copy(loadingMore = true, errorCode = null, errorServerMessage = null, errorTraceId = null)
                    silent ->
                        current.payload
                    refreshInPlace ->
                        current.payload.copy(errorCode = null, errorServerMessage = null, errorTraceId = null)
                    else ->
                        current.payload.copy(status = "loading", loadingMore = false, errorCode = null, errorServerMessage = null, errorTraceId = null)
                }
            reduce(
                current.copy(
                    payload = loadingPayload,
                    requestInFlight = true,
                    refreshing = showRefreshing && refreshInPlace,
                )
            )
            val result =
                runCatchingPreservingCancellation {
                    dataSource.fetchFilesPayload(
                        basePayload = basePayload,
                        cursor = cursor,
                        currentPayload = loadingPayload,
                        priority = priority,
                    )
                }.getOrElse {
                    DataResult.Error(ScreenError(code = "thread_files_network", retryable = true, traceId = null))
                }
            val latest = _state.value
            if (latest.basePayload.threadFilesRouteKey() != routeKey) {
                diagnosticsLogger?.invoke("thread_files_result reason=$reason ignored=true routeChanged=true")
                return
            }
            succeeded = result is DataResult.Content || result is DataResult.Empty
            val nextPayload =
                when (result) {
                    is DataResult.Content ->
                        result.data.copy(errorCode = null, errorServerMessage = null, errorTraceId = null)
                    is DataResult.Empty ->
                        latest.payload.copy(
                            status = if (latest.payload.items.isEmpty()) "empty" else "content",
                            hasMore = false,
                            loadingMore = false,
                            nextCursor = null,
                            errorCode = null,
                            errorServerMessage = null,
                            errorTraceId = null
                        )
                    is DataResult.Error ->
                        if (silent && latest.payload.status != "loading") {
                            latest.payload.copy(loadingMore = false)
                        } else {
                            latest.payload.copy(
                                status = if (latest.payload.items.isEmpty()) "error" else "content",
                                loadingMore = false,
                                errorCode = result.error.code,
                                errorServerMessage = null,
                                errorTraceId = result.error.traceId
                            )
                        }
                    is DataResult.NoPermission ->
                        latest.payload.copy(
                            status = "no_permission",
                            loadingMore = false,
                            errorCode = result.blocker.requiredCapability ?: result.blocker.code,
                            errorServerMessage = result.blocker.serverMessage,
                            errorTraceId = result.blocker.traceId
                        )
                }
            reduce(
                latest.copy(
                    payload = nextPayload,
                    requestInFlight = false,
                    initialFetchCompleted = latest.initialFetchCompleted || (cursor == null && succeeded),
                    refreshing = false,
                )
            )
            diagnosticsLogger?.invoke(
                "thread_files_result reason=$reason threadId=${basePayload.sourceThreadId.orEmpty()} " +
                    "cursor=${cursor.orEmpty()} status=${nextPayload.status} items=${nextPayload.items.size} " +
                    "hasMore=${nextPayload.hasMore} error=${nextPayload.errorCode.orEmpty()}"
            )
        } catch (cancellation: CancellationException) {
            cancelled = true
            throw cancellation
        } finally {
            if (requestGeneration == token) {
                requestJob = null
                requestJobIsFirstPage = false
            }
            completeFreshness(token = token, succeeded = succeeded, cancelled = cancelled)
        }
    }

    private fun dropArtifactsRequest() {
        artifactsGeneration += 1
        artifactsJob?.cancel()
        artifactsJob = null
    }

    /** The first page again (the tab opened, Retry, a pull, freshness): replaces the rows when it lands. */
    private fun loadArtifactsFirstPage(
        silent: Boolean = false,
        priority: DataRequestPriority = DataRequestPriority.Visible,
    ) {
        val api = artifactsApi ?: return
        val artifactsScope = artifactsScope ?: return
        val conversationId = _state.value.basePayload.threadFilesConversationId() ?: return
        dropArtifactsRequest()
        val generation = artifactsGeneration
        val shown = _state.value.artifacts
        if (!silent) {
            reduce(_state.value.copy(artifacts = shown.copy(loading = shown.items.isEmpty(), loadingMore = false)))
        }
        artifactsJob =
            scope.launch {
                val page =
                    api.loadConversationArtifacts(
                        serverId = artifactsScope.serverId,
                        conversationId = conversationId,
                        cursor = null,
                        priority = priority,
                    )
                if (generation != artifactsGeneration) return@launch
                val latest = _state.value.artifacts
                val next =
                    when {
                        page != null -> ThreadFilesArtifactsState(items = page.artifacts, nextCursor = page.nextCursor)
                        // A failed reload keeps what is shown; a failed first read shows none.
                        else -> latest.copy(loading = false, loadingMore = false)
                    }
                reduce(_state.value.copy(artifacts = next))
                diagnosticsLogger?.invoke(
                    "thread_files_artifacts_result ok=${page != null} items=${next.items.size} more=${next.nextCursor != null}"
                )
            }
    }

    private fun loadMoreArtifacts() {
        val api = artifactsApi ?: return
        val artifactsScope = artifactsScope ?: return
        val current = _state.value.artifacts
        val cursor = current.nextCursor ?: return
        if (current.loading || current.loadingMore) return
        val conversationId = _state.value.basePayload.threadFilesConversationId() ?: return
        val generation = artifactsGeneration
        reduce(_state.value.copy(artifacts = current.copy(loadingMore = true)))
        artifactsJob =
            scope.launch {
                val page = api.loadConversationArtifacts(artifactsScope.serverId, conversationId, cursor = cursor)
                if (generation != artifactsGeneration) return@launch
                val latest = _state.value.artifacts
                val next =
                    if (page == null) {
                        latest.copy(loadingMore = false)
                    } else {
                        // An Artifact updated while paging moves to the top: never listed twice.
                        val seen = latest.items.mapTo(HashSet()) { it.summary.id }
                        latest.copy(
                            items = latest.items + page.artifacts.filter { it.summary.id !in seen },
                            nextCursor = page.nextCursor,
                            loadingMore = false
                        )
                    }
                reduce(_state.value.copy(artifacts = next))
            }
    }

    private fun reduce(nextState: SharedThreadFilesState) {
        _state.value = nextState
    }

    private fun resetInFlightFlag() {
        val current = _state.value
        if (!current.requestInFlight && !current.payload.loadingMore) return
        reduce(
            current.copy(
                payload = current.payload.copy(loadingMore = false),
                requestInFlight = false,
                refreshing = false
            )
        )
    }
}

internal class SharedThreadFilesViewModel(
    dataSource: SharedThreadDataSource,
    diagnosticsLogger: ((String) -> Unit)? = null,
    artifactsApi: RaftConversationArtifactsApi? = null
) : ViewModel() {
    private val storeDelegate =
        lazy {
            SharedThreadFilesStore(
                dataSource = dataSource,
                scope = viewModelScope,
                diagnosticsLogger = diagnosticsLogger,
                artifactsApi = artifactsApi
            )
        }
    private val store: SharedThreadFilesStore by storeDelegate
    val state: StateFlow<SharedThreadFilesState>
        get() = store.state

    fun dispatch(intent: SharedThreadFilesIntent) {
        store.dispatch(intent)
    }

    override fun onCleared() {
        if (storeDelegate.isInitialized()) {
            store.clear()
        }
        super.onCleared()
    }
}

private fun RaftThreadScreenPayload.threadFilesRouteKey(): String =
    sourceThreadId?.takeIf { it.isNotBlank() }
        ?: streamChannelId?.takeIf { it.isNotBlank() }
        ?: instanceId

/** The conversation whose files the tab lists (`GET /api/channels/:id/files`): its Artifacts too. */
private fun RaftThreadScreenPayload.threadFilesConversationId(): String? = sourceThreadId?.takeIf { it.isNotBlank() }

internal fun RaftThreadScreenPayload.seedThreadFilesItems(): List<RaftThreadFileItem> {
    val sourceId = sourceThreadId.orEmpty()
    val isReplySurface = surfaceKind == RaftThreadSurfaceKind.ReplyThread
    val sourceLabel = if (isReplySurface) "Thread" else "Channel"
    val sourceType = if (isReplySurface) "thread" else "channel"
    val orderedMessages =
        buildList {
            addAll(messages.asReversed())
            originMessage?.let { origin ->
                if (messages.none { it.id == origin.id }) add(origin)
            }
        }
    return orderedMessages
        .asSequence()
        .filter { message ->
            message.deletedAt == null &&
                !message.hiddenForMe &&
                !message.activityPreviewSeed &&
                message.deliveryState == ThreadMessageDeliverySent &&
                message.attachments.isNotEmpty()
        }
        .flatMap { message ->
            message.attachments.asSequence().mapNotNull { attachment ->
                val cleanAttachmentId = attachment.id.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                RaftThreadFileItem(
                    attachmentId = cleanAttachmentId,
                    messageId = message.id,
                    channelId = sourceId,
                    name = attachment.name,
                    sizeBytes = attachment.sizeBytes,
                    sizeLabel = attachment.sizeLabel,
                    createdAtLabel = message.timestampLabel,
                    sourceLabel = sourceLabel,
                    sourceType = sourceType,
                    sourceChannelId = sourceId,
                    mimeType = attachment.mimeType,
                    thumbnailUrl = attachment.thumbnailUrl,
                    rasterPreviewUrl = attachment.rasterPreviewUrl,
                    hasThumbnail = attachment.hasThumbnail,
                    presentation = attachment.presentation,
                    sticker = attachment.sticker,
                    videoEncoding = attachment.videoEncoding,
                )
            }
        }
        .distinctBy { it.attachmentId }
        .toList()
}

internal fun RaftThreadScreenPayload.initialThreadFilesRoutePayload(): RaftThreadFilesPayload {
    val seededItems = seedThreadFilesItems()
    return if (seededItems.isNotEmpty()) {
        RaftThreadFilesPayload(
            instanceId = instanceId,
            status = "content",
            items = seededItems,
        )
    } else {
        RaftThreadFilesPayload(instanceId = instanceId)
    }
}
