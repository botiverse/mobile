package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.raftLogInfo
import build.raft.app.data.realtime.RaftRealtimeConnectionCauses

import build.raft.app.withKnownLatestDelegatedLabelsFrom
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.avatarWireValueForAvatarSlot
import build.raft.app.resolveInboxAnchorMessageId
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlin.time.Instant
import kotlin.time.TimeSource

private const val HomeSavedPageSize = 100
private val LegacySavedHydrationFallbackCodes =
    setOf("saved_by_ids_unsupported", "http_400", "http_404", "http_405", "http_422", "http_501")
private const val HomeSearchPageSize = 30
private const val SearchDebounceMillis = 250L

@RaftCoreInternalApi class SharedHomeSearchSavedStore(
    private val authStore: RaftAuthSessionStore,
    private val savedRepository: SavedRepository,
    private val searchRepository: SearchRepository,
    private val memberRepository: MemberRepository? = null,
    private val serverMembersStore: SharedServerMembersStore? = null,
    private val savedStateCache: SharedHomeSavedStateCache? = null,
    private val scope: CoroutineScope,
    private val timeRangeBoundsProvider: (SearchTimeRange) -> SearchIsoBounds = { SearchIsoBounds() },
    private val searchDebounceMillis: Long = SearchDebounceMillis,
    private val readReceiptCoordinator: ReadReceiptCoordinator? = null,
    private val readReceiptOwnerFactory: ((String, String) -> ReadReceiptOwner)? = null,
    private val diagnosticsLogger: (String) -> Unit = {},
    private val perfLogger: (String) -> Unit = { line -> raftLogInfo(GLOBAL_SEARCH_PERF_TAG, line) },
    private val personalizationRepository: SearchPersonalizationRepository? = null,
    private val nowMillis: () -> Long = ::defaultNowMillis,
    private val freshness: Flow<RaftFreshnessEvent> = RaftFreshnessSignal.events,
    private val freshnessNowMillis: () -> Long = ::raftForegroundGateNowMillis,
    private val freshnessLiveConnectionToken: (serverId: String) -> Long? = RaftRealtimeConnectionCauses::liveConnectionToken,
    private val channelEntityStore: SharedChannelEntityStore? = null,
) {
    private data class SavedFreshnessObserver(
        val serverId: String?,
        val visible: Boolean,
    )

    private val _state = MutableStateFlow(SharedHomeSearchSavedState())
    val state: StateFlow<SharedHomeSearchSavedState> = _state.asStateFlow()

    private var savedJob: Job? = null
    private var savedJobIsRefresh: Boolean = false
    private var savedHydrationJob: Job? = null
    private var savedHydrationToken: Long = 0L
    private var searchJob: Job? = null
    private var searchDebounceJob: Job? = null
    private var senderFiltersJob: Job? = null
    private var personalizationJob: Job? = null
    private var personalizationWriteJob: Job? = null
    private var savedRequestToken: Long = 0L
    private var searchRequestToken: Long = 0L
    private var searchPerfGeneration: Long = 0L
    private var senderFiltersRequestToken: Long = 0L
    private var personalizationRequestToken: Long = 0L
    private var senderFiltersOwner: SenderFiltersOwner? = null
    private var personalizationOwner: SearchPersonalizationOwner? = null
    private var personalizationPrewarmedOwner: SearchPersonalizationOwner? = null
    private var readPredictionRevisions: Map<ChannelId, Long> = emptyMap()
    private var savedOwner: SavedStateOwner? = null
    // Local saved relation state (`saved_message` sync, #raft-architecture:#84), keyed by
    // messageId and kept separate from per-channel message windows.
    private var savedSyncOwner: SavedStateOwner? = null
    private var savedSyncState: SavedMessageSyncState = createSavedMessageSyncState()
    private var savedSyncCompleteSnapshot: Boolean = false
    // Server-scoped Search state (message rows, sender filters, channel/sender selections) belongs
    // to this owner. The Search tab outlives a server switch, so a change of owner drops all of it.
    private var searchServerOwner: SearchServerOwner? = null
    // Key of the last completed message search currently represented by `state.search.items`.
    private var completedSearchKey: CompletedSearchKey? = null
    private var searchOpened = false
    // Saved has been asked for (opened, refreshed); a server switch then reloads it for the new server.
    private var savedFollowed = false
    private var savedServerScopeJob: Job? = null
    private var authEventsJob: Job? = null
    private var initialServerOwnerJob: Job? = null
    private var channelEntityObserveJob: Job? = null
    private val savedFreshnessObservers = mutableMapOf<Any, SavedFreshnessObserver>()
    private var savedFreshnessObserveJob: Job? = null
    private var savedFreshnessObservedServerId: String? = null
    private var activeSavedFreshnessToken: Long? = null
    private val savedFreshnessGate =
        RaftFreshnessGate(
            nowMillis = freshnessNowMillis,
            trackOutcome = true,
            // Saved has no realtime push events from other devices: a foreground return while the
            // socket stayed up still catches up once past the 10 s coalesce window.
            connectedForegroundSkipMillis = 0L,
            liveConnectionToken = freshnessLiveConnectionToken,
        )
    private val pendingSavedUnsaves = mutableMapOf<MessageId, PendingSavedUnsave>()
    // The Saved list's first page through the offline resource (stored copy first, then the network).
    private val savedListStore: RaftOfflineResourceStore<Unit, SavedListRecord>? by lazy {
        savedStateCache?.savedList?.store { key ->
            when (val result = savedRepository.loadInitial(ServerId(key.serverId), HomeSavedPageSize)) {
                is DataResult.Content -> DataResult.Content(result.data.toSavedListRecord())
                // Nothing saved is a fact too: stored as the empty list.
                is DataResult.Empty -> DataResult.Content(SavedListRecord(items = emptyList(), totalCount = 0, hasMore = false))
                is DataResult.Error -> DataResult.Error(result.error)
                is DataResult.NoPermission -> DataResult.NoPermission(result.blocker)
            }
        }
    }
    private val savedListBackgroundStore: RaftOfflineResourceStore<Unit, SavedListRecord>? by lazy {
        savedStateCache?.savedList?.store { key ->
            when (
                val result =
                    savedRepository.loadInitial(ServerId(key.serverId), HomeSavedPageSize, DataRequestPriority.Background)
            ) {
                is DataResult.Content -> DataResult.Content(result.data.toSavedListRecord())
                is DataResult.Empty -> DataResult.Content(SavedListRecord(items = emptyList(), totalCount = 0, hasMore = false))
                is DataResult.Error -> DataResult.Error(result.error)
                is DataResult.NoPermission -> DataResult.NoPermission(result.blocker)
            }
        }
    }
    private val savedOrderRanks = mutableMapOf<MessageId, Long>()
    private var nextSavedOrderRank = 0L

    init {
        readReceiptCoordinator?.let { coordinator ->
            scope.launch {
                coordinator.predictions.collect { prediction ->
                    applyReadReceiptPrediction(prediction)
                }
            }
            scope.launch {
                coordinator.failures.collect { failure ->
                    handleReadReceiptFailure(failure.request)
                }
            }
        }
        // The store is built lazily during composition on the main thread, so nothing here may
        // block (Hands ANR fa8f14bb / 0c46a9d0 / 736be855: `runBlocking` on `readSession()` parked
        // the main thread). UNDISPATCHED still finishes inline when the session lock is free, so
        // the first frame keeps the server owner; a contended lock suspends instead of blocking.
        initialServerOwnerJob =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val session =
                    try {
                        authStore.readSession()
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        return@launch
                    }
                adoptSearchServerOwner(SearchServerOwner.from(session), reload = false)
            }
        (authStore as? RaftAuthSessionEventSource)?.let { authEvents ->
            authEventsJob =
                scope.launch {
                    authEvents.authSessionEvents.collect { event ->
                        if (event !is AuthSessionEvent.TokensRotated) {
                            // A later session read owns the server from here on.
                            initialServerOwnerJob?.cancel()
                            reconcileSearchServerOwner()
                            refreshSearchPersonalization()
                        }
                    }
                }
        }
        if (personalizationRepository != null) {
            prewarmSearchPersonalization()
        }
        // Saved is per server like Search: the Saved page (the wide layout's inline list beside
        // the server rail) stays on screen across a server switch, so it follows the selection
        // instead of keeping the server it was opened on (artin, Android 1.25).
        savedServerScopeJob =
            scope.launch {
                authStore.raftServerScopeFlow().collect { serverScope -> followSavedServerScope(serverScope) }
            }
        // Hands afae9ebb: the From list and Search's person / agent hits are the server's member
        // directory, so they must always agree with it. A copy taken when Search opened went stale
        // in the kept-alive Search tab: an agent created afterwards was in the directory (refreshed
        // by the create) but never findable in Search. Follow the directory; no extra requests.
        serverMembersStore?.let { members ->
            scope.launch {
                members.state
                    .map { current ->
                        senderFiltersOwner?.let { owner -> owner to current.entryFor(owner.serverId)?.members }
                    }
                    .distinctUntilChanged()
                    .collect { followed -> followed?.first?.let(::followMemberDirectory) }
            }
        }
        channelEntityStore?.let { entityStore ->
            channelEntityObserveJob =
                scope.launch {
                    entityStore.state.collect { entityState ->
                        applyCanonicalChannelEntities(entityState)
                    }
                }
        }
    }

    private fun List<InboxItem>.overlayCanonicalChannels(serverId: String?): List<InboxItem> {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return this
        val entityState = channelEntityStore?.state?.value ?: return this
        if (isEmpty() || entityState.isEmpty()) return this
        var changed = false
        val mapped =
            map { item ->
                val patched = item.withCanonicalChannelEntities(cleanServerId, entityState)
                if (patched !== item) changed = true
                patched
            }
        return if (changed) mapped else this
    }

    private fun applyCanonicalChannelEntities(entityState: ChannelEntityStoreState) {
        if (entityState.isEmpty()) return
        val current = _state.value
        val savedServerId = savedOwner?.serverId?.value ?: savedSyncOwner?.serverId?.value
        var savedChanged = false
        val nextSaved =
            if (!savedServerId.isNullOrBlank() && current.saved.items.isNotEmpty()) {
                val mapped =
                    current.saved.items.map { item ->
                        val patched = item.withCanonicalChannelEntities(savedServerId, entityState)
                        if (patched !== item) savedChanged = true
                        patched
                    }
                if (savedChanged) current.saved.copy(items = mapped) else current.saved
            } else {
                current.saved
            }
        val searchServerId = searchServerOwner?.serverId?.value ?: current.search.serverId
        var searchChanged = false
        val nextSearch =
            if (!searchServerId.isNullOrBlank() && current.search.items.isNotEmpty()) {
                val mapped =
                    current.search.items.map { item ->
                        val patched = item.withCanonicalChannelEntities(searchServerId, entityState)
                        if (patched !== item) searchChanged = true
                        patched
                    }
                if (searchChanged) current.search.copy(items = mapped) else current.search
            } else {
                current.search
            }
        if (savedChanged || searchChanged) {
            _state.value = current.copy(saved = nextSaved, search = nextSearch)
        }
    }

    /**
     * Drops the Saved rows of a server the user left and, when Saved was asked for, loads the new
     * server's list. Content loaded for [serverScope] itself (or nothing loaded yet) is left alone.
     */
    private fun followSavedServerScope(serverScope: RaftServerScopeKey?) {
        val loadedFor = savedOwner ?: savedSyncOwner ?: return
        val serverId = serverScope?.serverId
        if (serverScope != null && serverId != null && loadedFor == SavedStateOwner(ServerId(serverId), serverScope.accountId)) return
        diagnosticsLogger(
            "saved_server_owner_changed from=${loadedFor.serverId.value} to=${serverId ?: "_"} reload=$savedFollowed"
        )
        clearSavedSummary()
        if (savedFollowed && serverId != null) loadSaved(refresh = true, pullRefresh = false)
    }

    /** Re-derives the loaded sender filters from the member directory after it changed. */
    private fun followMemberDirectory(owner: SenderFiltersOwner) {
        val members = serverMembersStore ?: return
        // An in-flight load publishes the same directory itself; before the first load there is
        // nothing to follow, and a different owner means a server switch is being handled.
        if (!searchOpened || senderFiltersOwner != owner || senderFiltersJob?.isActive == true) return
        val directory = members.currentServerMembers(owner.serverId)
        if (directory.isEmpty()) return
        val next = directory.toSearchSenderFilters(owner.principalId, owner.serverId)
        val current = _state.value.search
        if (next == current.senderFilters) return
        _state.value = _state.value.copy(search = current.copy(senderFilters = next, senderFiltersErrorCode = null))
        diagnosticsLogger("store_load domain=home_search_sender_filters result=directory_follow count=${next.size}")
    }

    /** Re-reads the session's server and drops server-scoped Search state when it changed. */
    private suspend fun reconcileSearchServerOwner(): SearchServerOwner? {
        val owner = SearchServerOwner.from(runCatching { authStore.readSession() }.getOrNull())
        adoptSearchServerOwner(owner, reload = true)
        return owner
    }

    /**
     * Adopts [owner] as the server Search results belong to. When it replaces a different owner
     * (a server or account switch), Search starts over on the new server, as in Slack/Discord where
     * search is per workspace: the query, its results and every filter are dropped and any in-flight
     * search / sender-filter request is invalidated, so nothing from the previous server can reach
     * the new one, and the old query is not re-run there. The first adoption (no previous owner)
     * only records the server and keeps whatever the user already typed. With [reload], an open
     * Search reloads the new server's sender filters.
     */
    private fun adoptSearchServerOwner(owner: SearchServerOwner?, reload: Boolean) {
        val previous = searchServerOwner
        if (owner == previous) return
        searchServerOwner = owner
        if (previous == null) {
            _state.value = _state.value.copy(search = _state.value.search.copy(serverId = owner?.serverId?.value))
            return
        }
        diagnosticsLogger(
            "search_server_owner_changed from=${previous.serverId.value} to=${owner?.serverId?.value ?: "_"}"
        )
        searchJob?.cancel()
        searchJob = null
        searchDebounceJob?.cancel()
        searchDebounceJob = null
        senderFiltersJob?.cancel()
        senderFiltersJob = null
        searchRequestToken++
        senderFiltersRequestToken++
        completedSearchKey = null
        senderFiltersOwner = null
        readPredictionRevisions = emptyMap()
        _state.value =
            _state.value.copy(
                search =
                    _state.value.search.copy(
                        serverId = owner?.serverId?.value,
                        // The query and filters were typed for the server the user left; the
                        // search box empties instead of re-running them here.
                        query = "",
                        timeRange = SearchTimeRange.Any,
                        myMessagesOnly = false,
                        selectedScopes = emptyList(),
                        selectedSenderId = null,
                        selectedChannelId = null,
                        senderFilters = emptyList(),
                        senderFiltersLoading = false,
                        senderFiltersErrorCode = null,
                        items = emptyList(),
                        totalCount = 0,
                        searched = false,
                        loading = false,
                        refreshing = false,
                        loadingMore = false,
                        querySearchPending = false,
                        empty = false,
                        hasMore = false,
                        nextOffset = null,
                        nextCursor = null,
                        tooBroad = false,
                        relevanceFallback = false,
                        searchIncomplete = false,
                        searchedThrough = null,
                        mayLackMessages = false,
                        errorCode = null,
                        errorOnLoadMore = false,
                        nextPageRestartsSearch = false,
                        noPermissionCode = null,
                        resultQuery = null,
                    )
            )
        if (!reload || owner == null) return
        if (searchOpened) loadSenderFilters()
    }

    fun dispatch(intent: SharedHomeSearchSavedIntent) {
        when (intent) {
            SharedHomeSearchSavedIntent.ClearSavedSummary -> clearSavedSummary()
            SharedHomeSearchSavedIntent.OpenSearch -> {
                searchOpened = true
                loadSenderFilters()
                refreshSearchPersonalization()
                val current = _state.value.search
                if (current.mayLackMessages && current.hasMessageSearchIntent() && !current.loading && !current.refreshing) {
                    runSearch(refresh = true, keepLoadedDepth = true)
                }
            }
            SharedHomeSearchSavedIntent.OpenSaved -> {
                savedFollowed = true
                val saved = _state.value.saved
                if (!saved.loading && !saved.refreshing) loadSaved(refresh = true, pullRefresh = false)
            }
            SharedHomeSearchSavedIntent.RefreshSaved -> {
                savedFollowed = true
                loadSaved(refresh = true, pullRefresh = false)
            }
            SharedHomeSearchSavedIntent.PullRefreshSaved -> {
                savedFollowed = true
                loadSaved(refresh = true, pullRefresh = true)
            }
            is SharedHomeSearchSavedIntent.ObserveSavedFreshness ->
                observeSavedFreshness(intent.token, intent.serverId, intent.visible)
            is SharedHomeSearchSavedIntent.StopObservingSavedFreshness ->
                stopObservingSavedFreshness(intent.token)
            SharedHomeSearchSavedIntent.LoadMoreSaved -> loadSaved(refresh = false)
            is SharedHomeSearchSavedIntent.Unsave -> unsave(intent.item)
            is SharedHomeSearchSavedIntent.SearchQueryChanged -> {
                _state.value =
                    _state.value.copy(
                        search =
                            _state.value.search.copy(
                                query = intent.query,
                                querySearchPending = toMessageSearchQuery(intent.query).isNotBlank()
                            )
                    )
                scheduleSearchRefresh()
            }
            SharedHomeSearchSavedIntent.SubmitSearch -> runSearch(refresh = true)
            SharedHomeSearchSavedIntent.RefreshSearch -> runSearch(refresh = true, keepLoadedDepth = true)
            SharedHomeSearchSavedIntent.LoadMoreSearch -> loadMoreSearch()
            is SharedHomeSearchSavedIntent.PreselectSearchChannel -> {
                _state.value =
                    _state.value.copy(search = _state.value.search.copy(selectedChannelId = intent.channelId))
            }
            is SharedHomeSearchSavedIntent.SetSearchChannel -> {
                _state.value =
                    _state.value.copy(search = _state.value.search.copy(selectedChannelId = intent.channelId))
                scheduleSearchRefresh()
            }
            is SharedHomeSearchSavedIntent.SetSearchSender -> {
                // One sender at most, like the web: picking another replaces the current one.
                val currentSearch = _state.value.search
                val senderId = intent.senderId?.trim()?.takeIf { it.isNotBlank() }
                val senderKind = senderId?.let { id -> currentSearch.senderFilters.firstOrNull { it.id == id }?.kind }
                _state.value =
                    _state.value.copy(
                        search =
                            currentSearch.copy(
                                selectedSenderId = senderId,
                                selectedScopes =
                                    if (senderKind != null) {
                                        currentSearch.selectedScopes.withSenderKindConflictResolved(senderKind)
                                    } else {
                                        currentSearch.selectedScopes
                                    },
                                myMessagesOnly = false
                            )
                    )
                scheduleSearchRefresh()
            }
            is SharedHomeSearchSavedIntent.SetSearchSort -> {
                _state.value = _state.value.copy(search = _state.value.search.copy(sort = intent.sort))
                scheduleSearchRefresh()
            }
            is SharedHomeSearchSavedIntent.SetSearchTimeRange -> {
                _state.value = _state.value.copy(search = _state.value.search.copy(timeRange = intent.range))
                scheduleSearchRefresh()
            }
            is SharedHomeSearchSavedIntent.ToggleSearchScope -> {
                val currentSearch = _state.value.search
                val selectedScopes = currentSearch.selectedScopes.toggleSearchScope(intent.scope)
                val exclusiveKind = selectedScopes.exclusiveSenderKind()
                _state.value =
                    _state.value.copy(
                        search =
                            currentSearch.copy(
                                selectedScopes = selectedScopes,
                                selectedSenderId =
                                    currentSearch.selectedSenderId?.takeIf { senderId ->
                                        exclusiveKind == null ||
                                            currentSearch.senderFilters.firstOrNull { it.id == senderId }?.kind
                                                ?.let { it == exclusiveKind } != false
                                    },
                                myMessagesOnly = currentSearch.myMessagesOnly && exclusiveKind != MemberKind.Agent
                            )
                    )
                scheduleSearchRefresh()
            }
            SharedHomeSearchSavedIntent.ClearSearchScopes -> {
                _state.value = _state.value.copy(search = _state.value.search.copy(selectedScopes = emptyList()))
                scheduleSearchRefresh()
            }
            is SharedHomeSearchSavedIntent.SetMyMessagesOnly -> {
                _state.value =
                    _state.value.copy(
                        search =
                            _state.value.search.copy(
                                myMessagesOnly = intent.enabled,
                                selectedSenderId = if (intent.enabled) null else _state.value.search.selectedSenderId,
                                selectedScopes =
                                    if (intent.enabled) {
                                        _state.value.search.selectedScopes.withSenderKindConflictResolved(MemberKind.Human)
                                    } else {
                                        _state.value.search.selectedScopes
                                    }
                            )
                    )
                scheduleSearchRefresh()
            }
            SharedHomeSearchSavedIntent.ClearSearchFilters -> {
                _state.value =
                    _state.value.copy(
                        search =
                            _state.value.search.copy(
                                myMessagesOnly = false,
                                selectedSenderId = null,
                                selectedScopes = emptyList(),
                                selectedChannelId = null,
                                timeRange = SearchTimeRange.Any
                            )
                    )
                scheduleSearchRefresh()
            }
            is SharedHomeSearchSavedIntent.RecordSuccessfulSearchOpen -> {
                recordSuccessfulSearchOpen(intent)
            }
            is SharedHomeSearchSavedIntent.RemoveSearchHistoryEntry -> {
                mutateSearchPersonalization { repository, owner, timestamp ->
                    repository.removeHistoryEntry(owner, intent.query, timestamp)
                }
            }
            SharedHomeSearchSavedIntent.ClearSearchHistory -> {
                mutateSearchPersonalization { repository, owner, timestamp ->
                    repository.clearHistory(owner, timestamp)
                }
            }
        }
    }

    private fun clearSavedSummary() {
        savedJob?.cancel()
        savedJob = null
        savedHydrationJob?.cancel()
        savedHydrationJob = null
        savedRequestToken++
        savedHydrationToken++
        pendingSavedUnsaves.clear()
        clearSavedOrderRanks()
        savedOwner = null
        savedSyncOwner = null
        savedSyncState = createSavedMessageSyncState()
        savedSyncCompleteSnapshot = false
        activeSavedFreshnessToken = null
        savedFreshnessGate.reset()
        _state.value = _state.value.copy(saved = SharedHomeSavedPanelState())
    }

    fun clear() {
        savedJob?.cancel()
        savedHydrationJob?.cancel()
        searchJob?.cancel()
        searchDebounceJob?.cancel()
        senderFiltersJob?.cancel()
        personalizationJob?.cancel()
        personalizationWriteJob?.cancel()
        authEventsJob?.cancel()
        authEventsJob = null
        savedServerScopeJob?.cancel()
        savedServerScopeJob = null
        channelEntityObserveJob?.cancel()
        channelEntityObserveJob = null
        savedFreshnessObserveJob?.cancel()
        savedFreshnessObserveJob = null
        savedFreshnessObservers.clear()
        savedFreshnessObservedServerId = null
        activeSavedFreshnessToken = null
        savedFreshnessGate.reset()
        savedFollowed = false
        initialServerOwnerJob?.cancel()
        initialServerOwnerJob = null
        savedJob = null
        savedHydrationJob = null
        searchJob = null
        searchDebounceJob = null
        senderFiltersJob = null
        personalizationJob = null
        personalizationWriteJob = null
        savedRequestToken++
        savedHydrationToken++
        searchRequestToken++
        senderFiltersRequestToken++
        personalizationRequestToken++
        completedSearchKey = null
        senderFiltersOwner = null
        personalizationOwner = null
        personalizationPrewarmedOwner = null
        pendingSavedUnsaves.clear()
        clearSavedOrderRanks()
        savedOwner = null
        savedSyncOwner = null
        savedSyncState = createSavedMessageSyncState()
        savedSyncCompleteSnapshot = false
    }

    /**
     * Local saved message ids for `(serverId, userId)` when a complete Saved snapshot has been
     * loaded and no reset is pending (`!needsSnapshot`). Returns null before a complete snapshot
     * lands, while `hasMore` is true, after a reset / `savedReset`, or for another server/account
     * so callers fall back to `POST channels/saved/check`.
     */
    fun localSavedMessageIdsOrNull(serverId: ServerId, userId: String): Set<String>? {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return null
        val cleanUserId = userId.trim().takeIf { it.isNotEmpty() } ?: return null
        if (savedSyncOwner != SavedStateOwner(ServerId(cleanServerId), cleanUserId)) return null
        if (!savedSyncCompleteSnapshot || savedSyncState.needsSnapshot) return null
        return savedSyncState.entries.keys
            .filterTo(LinkedHashSet()) { MessageId(it) !in pendingSavedUnsaves }
    }

    /** Current local saved-sync relation state for `(serverId, userId)`, or null when owned by another scope. */
    fun savedSyncStateOrNull(serverId: ServerId, userId: String): SavedMessageSyncState? {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return null
        val cleanUserId = userId.trim().takeIf { it.isNotEmpty() } ?: return null
        return savedSyncState.takeIf { savedSyncOwner == SavedStateOwner(ServerId(cleanServerId), cleanUserId) }
    }

    /** Optimistically records a local save in the saved relation state (reconciled by incoming `saved_message` changes). */
    fun recordLocalSaveOptimistic(
        serverId: ServerId,
        userId: String,
        messageId: MessageId,
        channelId: ChannelId,
        savedAt: String? = null,
    ) {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanUserId = userId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanMessageId = messageId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanChannelId = channelId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val owner = SavedStateOwner(ServerId(cleanServerId), cleanUserId)
        if (savedSyncOwner != null && savedSyncOwner != owner) return
        if (savedSyncOwner == null) {
            savedSyncOwner = owner
            savedSyncState = createSavedMessageSyncState(needsSnapshot = true)
            savedSyncCompleteSnapshot = false
        }
        val resolvedSavedAt =
            savedAt?.trim()?.takeIf { it.isNotEmpty() }
                ?: Instant.fromEpochMilliseconds(nowMillis()).toString()
        val row = RaftSyncSavedMessageRow(messageId = cleanMessageId, channelId = cleanChannelId, savedAt = resolvedSavedAt)
        savedSyncState = savedSyncState.copy(entries = savedSyncState.entries + (cleanMessageId to row))
    }

    /** Optimistically records a local unsave in the saved relation state and panel list (reconciled by incoming `saved_message` changes). */
    fun recordLocalUnsaveOptimistic(
        serverId: ServerId,
        userId: String,
        messageId: MessageId,
    ) {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanUserId = userId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanMessageId = messageId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val owner = SavedStateOwner(ServerId(cleanServerId), cleanUserId)
        if (savedSyncOwner == owner && cleanMessageId in savedSyncState.entries) {
            savedSyncState = savedSyncState.copy(entries = savedSyncState.entries - cleanMessageId)
        }
        val current = _state.value.saved
        if (savedOwner == owner && (current.loaded || current.items.isNotEmpty())) {
            val remaining = current.items.filterNot { it.savedMessageIdOrNull()?.value == cleanMessageId }
            if (remaining.size != current.items.size) {
                val removedCount = current.items.size - remaining.size
                val nextTotalCount =
                    if (savedSyncCompleteSnapshot && !current.hasMore) {
                        savedSyncState.entries.keys.count { MessageId(it) !in pendingSavedUnsaves }
                    } else {
                        (current.totalCount - removedCount).coerceAtLeast(remaining.size)
                    }
                val nextState =
                    current.copy(
                        items = remaining,
                        totalCount = nextTotalCount,
                        empty = remaining.isEmpty() && !current.hasMore,
                    )
                _state.value = _state.value.copy(saved = nextState)
                synchronizeSavedOrderRanks(remaining, replace = true)
                writeSavedStateCache()
            }
        }
    }

    /**
     * Applies incremental `saved_message` changes and optional `savedReset` from `GET /api/sync/changes`
     * (`#raft-architecture:#84`).
     */
    suspend fun applySavedSyncChanges(
        serverId: String,
        changes: List<RaftSyncSavedMessageChange>,
        savedReset: RaftSyncSavedReset?,
    ) {
        if (changes.isEmpty() && savedReset == null) return
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val session = runCatching { authStore.readSession() }.getOrNull() ?: return
        val activeServerId = session.currentServerId?.trim()
        if (activeServerId != cleanServerId && savedOwner?.serverId?.value != cleanServerId) return
        val owner = SavedStateOwner(ServerId(cleanServerId), session.user.id)
        if (savedSyncOwner != owner) {
            savedHydrationJob?.cancel()
            savedHydrationJob = null
            savedHydrationToken++
            savedSyncOwner = owner
            savedSyncState = createSavedMessageSyncState(needsSnapshot = true)
            savedSyncCompleteSnapshot = false
        }
        val pullResult =
            applySavedMessageSyncPull(
                state = savedSyncState,
                pull = SavedMessageSyncPullInput(
                    reset = null,
                    savedReset = savedReset,
                    changes = changes,
                ),
            )
        savedSyncState = pullResult.state
        if (pullResult.state.needsSnapshot) {
            savedSyncCompleteSnapshot = false
        }

        val deletedIds =
            changes
                .filterIsInstance<RaftSyncChange.SavedMessageDelete>()
                .map { it.id }
                .filterTo(LinkedHashSet()) { it !in savedSyncState.entries }
        val upsertedById =
            changes
                .filterIsInstance<RaftSyncChange.SavedMessageUpsert>()
                .associate { it.row.messageId to it.row }
                .filterKeys { it in savedSyncState.entries }

        val currentSaved = _state.value.saved
        val panelActiveForOwner = savedOwner == owner && (currentSaved.loaded || currentSaved.items.isNotEmpty())
        if (panelActiveForOwner) {
            deletedIds.forEach { id -> pendingSavedUnsaves.remove(MessageId(id)) }
            var itemsMutated = false
            var needsCanonicalResort = false
            var removedCount = 0
            val updatedItems = ArrayList<InboxItem>(currentSaved.items.size)
            for (item in currentSaved.items) {
                val msgId = item.savedMessageIdOrNull()?.value
                if (msgId != null && msgId in deletedIds) {
                    itemsMutated = true
                    removedCount += 1
                    continue
                }
                val upsert = msgId?.let(upsertedById::get)
                if (upsert != null && item.savedAt != upsert.savedAt) {
                    updatedItems += item.copy(savedAt = upsert.savedAt)
                    itemsMutated = true
                    needsCanonicalResort = true
                } else {
                    updatedItems += item
                }
            }
            if (itemsMutated) {
                val finalItems =
                    if (needsCanonicalResort) {
                        updatedItems.sortedCanonicalSaved(savedSyncState.entries)
                    } else {
                        updatedItems
                    }
                val nextTotalCount =
                    if (savedSyncCompleteSnapshot && !currentSaved.hasMore) {
                        savedSyncState.entries.keys.count { MessageId(it) !in pendingSavedUnsaves }
                    } else {
                        (currentSaved.totalCount - removedCount).coerceAtLeast(finalItems.size)
                    }
                val nextSavedState =
                    currentSaved.copy(
                        items = finalItems,
                        totalCount = nextTotalCount,
                        empty = finalItems.isEmpty() && !currentSaved.hasMore,
                    )
                _state.value = _state.value.copy(saved = nextSavedState)
                synchronizeSavedOrderRanks(finalItems, replace = true)
                writeSavedStateCache()
                if (deletedIds.isNotEmpty()) {
                    savedStateCache?.savedList?.let { resource ->
                        resource.key(owner.userId, owner.serverId.value, Unit)?.let { key ->
                            resource.update(key) { record ->
                                deletedIds.fold(record) { acc, id -> acc.withoutMessage(MessageId(id)) }
                            }
                        }
                    }
                }
            }
        } else if (deletedIds.isNotEmpty()) {
            deletedIds.forEach { id ->
                savedStateCache?.recordMessageUnsaved(owner.serverId.value, owner.userId, MessageId(id))
            }
        }

        if (pullResult.action == SavedMessageSyncPullAction.Resnapshot) {
            savedHydrationJob?.cancel()
            savedHydrationJob = null
            savedHydrationToken++
            if (savedFollowed || panelActiveForOwner) {
                loadSaved(refresh = true, pullRefresh = false, silent = true, force = true)
            }
            return
        }

        val shouldHydratePanel = panelActiveForOwner || (savedFollowed && savedOwner == owner)
        if (shouldHydratePanel && upsertedById.isNotEmpty()) {
            val heldIds = LinkedHashSet<String>()
            _state.value.saved.items.mapNotNullTo(heldIds) { it.savedMessageIdOrNull()?.value }
            pendingSavedUnsaves.keys.mapTo(heldIds) { it.value }
            val missingIds = missingSavedHydrationIds(savedSyncState, heldIds, SAVED_MESSAGE_IDS_MAX)
            if (missingIds.isNotEmpty()) {
                hydrateMissingSavedMessages(owner, missingIds)
            }
        }
    }

    /**
     * Handles a full stream `reset` (`too_old` / `too_many` / `forced`) from `GET /api/sync/changes`:
     * marks local saved state as needing a snapshot while preserving held UI rows, and reloads
     * `GET /api/channels/saved` when Saved is followed or loaded for [serverId].
     */
    suspend fun onSavedFullReset(serverId: String) {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val session = runCatching { authStore.readSession() }.getOrNull() ?: return
        val activeServerId = session.currentServerId?.trim()
        if (activeServerId != cleanServerId && savedOwner?.serverId?.value != cleanServerId) return
        val owner = SavedStateOwner(ServerId(cleanServerId), session.user.id)
        savedHydrationJob?.cancel()
        savedHydrationJob = null
        savedHydrationToken++
        if (savedSyncOwner == owner) {
            savedSyncState =
                applySavedMessageSyncPull(
                    state = savedSyncState,
                    pull = SavedMessageSyncPullInput(
                        reset = RaftSyncReset(reason = "full_reset", snapshots = emptySet()),
                        savedReset = null,
                        changes = emptyList(),
                    ),
                ).state
        } else {
            savedSyncOwner = owner
            savedSyncState = createSavedMessageSyncState(needsSnapshot = true)
        }
        savedSyncCompleteSnapshot = false
        val panelActiveForOwner = savedOwner == owner && (_state.value.saved.loaded || _state.value.saved.items.isNotEmpty())
        if (savedFollowed || panelActiveForOwner) {
            loadSaved(refresh = true, pullRefresh = false, silent = true, force = true)
        }
    }

    private fun hydrateMissingSavedMessages(
        owner: SavedStateOwner,
        requestedIds: List<String>,
    ) {
        if (requestedIds.isEmpty()) return
        savedHydrationJob?.cancel()
        val token = ++savedHydrationToken
        savedHydrationJob =
            scope.launch {
                try {
                    when (val result = savedRepository.loadByIds(owner.serverId, requestedIds)) {
                        is DataResult.Content,
                        is DataResult.Empty -> {
                            if (token != savedHydrationToken || savedSyncOwner != owner) return@launch
                            val returnedItems = (result as? DataResult.Content)?.data.orEmpty()
                            val returnedById =
                                returnedItems
                                    .mapNotNull { item -> item.savedMessageIdOrNull()?.value?.let { it to item } }
                                    .toMap()
                            savedSyncState =
                                applySavedHydrationResult(
                                    state = savedSyncState,
                                    requestedIds = requestedIds,
                                    returnedIds = returnedById.keys,
                                )
                            // Keep authoritative savedAt / channelId from hydrated rows still present in state.
                            if (returnedById.isNotEmpty()) {
                                val refreshedEntries = LinkedHashMap(savedSyncState.entries)
                                var updated = false
                                for ((id, item) in returnedById) {
                                    if (id in refreshedEntries) {
                                        val row = item.toSyncSavedRowOrNull()
                                        if (row != null && row.savedAt.isNotEmpty() && refreshedEntries[id] != row) {
                                            refreshedEntries[id] = row
                                            updated = true
                                        }
                                    }
                                }
                                if (updated) {
                                    savedSyncState = savedSyncState.copy(entries = refreshedEntries)
                                }
                            }
                            val omittedIds = requestedIds.filterTo(LinkedHashSet()) { it !in returnedById }
                            val current = _state.value.saved
                            val panelActiveForOwner =
                                savedOwner == owner && (current.loaded || current.items.isNotEmpty() || savedFollowed)
                            if (panelActiveForOwner) {
                                val mergedById = LinkedHashMap<String, InboxItem>()
                                for (item in current.items) {
                                    val id = item.savedMessageIdOrNull()?.value ?: item.key
                                    if (id in omittedIds) continue
                                    if (MessageId(id) in pendingSavedUnsaves) continue
                                    mergedById[id] = item
                                }
                                for ((id, item) in returnedById) {
                                    if (id !in savedSyncState.entries) continue
                                    if (MessageId(id) in pendingSavedUnsaves) continue
                                    val rowSavedAt = savedSyncState.entries[id]?.savedAt
                                    val hydratedItem =
                                        if (item.savedAt.isNullOrBlank() && !rowSavedAt.isNullOrBlank()) {
                                            item.copy(savedAt = rowSavedAt)
                                        } else {
                                            item
                                        }
                                    mergedById[id] = hydratedItem
                                }
                                val mergedItems =
                                    mergedById.values
                                        .toList()
                                        .sortedCanonicalSaved(savedSyncState.entries)
                                        .overlayCanonicalChannels(owner.serverId.value)
                                val nextTotalCount =
                                    if (savedSyncCompleteSnapshot && !current.hasMore) {
                                        savedSyncState.entries.keys.count { MessageId(it) !in pendingSavedUnsaves }
                                    } else {
                                        (current.totalCount + (mergedItems.size - current.items.size))
                                            .coerceAtLeast(mergedItems.size)
                                    }
                                val nextSavedState =
                                    current.copy(
                                        items = mergedItems,
                                        totalCount = nextTotalCount,
                                        loaded = true,
                                        empty = mergedItems.isEmpty() && !current.hasMore,
                                    )
                                _state.value = _state.value.copy(saved = nextSavedState)
                                synchronizeSavedOrderRanks(mergedItems, replace = true)
                                writeSavedStateCache()
                                savedStateCache?.savedList?.let { resource ->
                                    resource.key(owner.userId, owner.serverId.value, Unit)?.let { key ->
                                        resource.update(key) {
                                            SavedListRecord(
                                                items = mergedItems,
                                                totalCount = nextTotalCount,
                                                hasMore = current.hasMore,
                                                nextOffset = current.nextOffset,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        is DataResult.Error -> {
                            val legacyFallback =
                                result.error.code in LegacySavedHydrationFallbackCodes
                            diagnosticsLogger(
                                "saved_sync_hydrate_failed serverId=${owner.serverId.value} count=${requestedIds.size} code=${result.error.code} fallbackSnapshot=$legacyFallback"
                            )
                            if (legacyFallback && token == savedHydrationToken && savedSyncOwner == owner) {
                                val current = _state.value.saved
                                val panelActiveForOwner =
                                    savedOwner == owner && (current.loaded || current.items.isNotEmpty() || savedFollowed)
                                if (panelActiveForOwner) {
                                    loadSaved(refresh = true, pullRefresh = false, silent = true, force = true)
                                }
                            }
                        }
                        is DataResult.NoPermission -> {
                            diagnosticsLogger(
                                "saved_sync_hydrate_failed serverId=${owner.serverId.value} count=${requestedIds.size} code=${result.blocker.code}"
                            )
                        }
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    diagnosticsLogger(
                        "saved_sync_hydrate_failed serverId=${owner.serverId.value} count=${requestedIds.size} exception=${error::class.simpleName ?: "unknown"}"
                    )
                }
            }
    }

    private suspend fun applyReadReceiptPrediction(prediction: ReadReceiptPrediction) {
        val session = authStore.readSession() ?: return
        val serverId = session.currentServerId ?: return
        val owner = readReceiptOwnerFactory?.invoke(serverId, session.user.id) ?: return
        if (owner != prediction.owner) return
        val previousRevision = readPredictionRevisions[prediction.channelId]
        if (previousRevision != null && previousRevision >= prediction.revision) return
        readPredictionRevisions = readPredictionRevisions + (prediction.channelId to prediction.revision)
        fun List<InboxItem>.clearPredictedUnread(): List<InboxItem> =
            map { item ->
                if (item.readReceiptChannelId() == prediction.channelId && item.unreadCount > 0) {
                    item.copy(unreadCount = 0, firstUnreadMessageId = null, hasMention = false)
                } else {
                    item
                }
            }
        _state.value =
            _state.value.copy(
                saved = _state.value.saved.copy(items = _state.value.saved.items.clearPredictedUnread()),
                search = _state.value.search.copy(items = _state.value.search.items.clearPredictedUnread())
            )
    }

    private suspend fun handleReadReceiptFailure(request: ReadReceiptRequest) {
        val session = authStore.readSession() ?: return
        val serverId = session.currentServerId ?: return
        val owner = readReceiptOwnerFactory?.invoke(serverId, session.user.id) ?: return
        if (owner != request.owner || readPredictionRevisions[request.channelId] != request.revision) return
        readPredictionRevisions = readPredictionRevisions - request.channelId
        if (_state.value.saved.loaded) loadSaved(refresh = true, pullRefresh = false)
        if (_state.value.search.searched) runSearch(refresh = true, keepLoadedDepth = true)
    }

    private fun loadSenderFilters() {
        if (memberRepository == null && serverMembersStore == null) return
        senderFiltersJob?.cancel()
        val requestToken = ++senderFiltersRequestToken
        senderFiltersJob =
            scope.launch {
                val startedAt = TimeSource.Monotonic.markNow()
                var requestOwner: SenderFiltersOwner? = null
                try {
                    val session = authStore.readSession()
                        ?: return@launch setSenderFiltersErrorIfActive(requestToken, "unauthenticated")
                    val serverId = session.currentServerId?.let(::ServerId)
                        ?: return@launch setSenderFiltersErrorIfActive(requestToken, "server_missing")
                    val owner = SenderFiltersOwner(serverId = serverId, principalId = session.user.id)
                    requestOwner = owner
                    if (requestToken != senderFiltersRequestToken) return@launch
                    val ownerChanged = senderFiltersOwner != null && senderFiltersOwner != owner
                    senderFiltersOwner = owner
                    _state.value =
                        _state.value.copy(
                            search =
                                _state.value.search.copy(
                                    senderFilters =
                                        if (ownerChanged) emptyList() else _state.value.search.senderFilters,
                                    senderFiltersLoading = true,
                                    senderFiltersErrorCode = null,
                                )
                        )
                    val result = loadSearchSenderFilters(serverId, DataRequestPriority.Visible, session.user.id)
                    diagnosticsLogger(
                        "store_load domain=home_search_sender_filters result=${result.senderFiltersDiagnosticsResult()} " +
                            "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                    )
                    if (!senderFiltersRequestStillActive(requestToken, owner)) return@launch
                    when (result) {
                        is DataResult.Content ->
                            _state.value =
                                _state.value.copy(
                                    search =
                                        _state.value.search.copy(
                                            senderFilters = result.data,
                                            senderFiltersLoading = false,
                                            senderFiltersErrorCode = null
                                        )
                                )
                        is DataResult.Empty ->
                            _state.value =
                                _state.value.copy(
                                    search =
                                        _state.value.search.copy(
                                            senderFilters = emptyList(),
                                            senderFiltersLoading = false,
                                            senderFiltersErrorCode = null
                                        )
                                )
                        is DataResult.Error -> setSenderFiltersErrorIfActive(requestToken, result.error.code)
                        is DataResult.NoPermission -> setSenderFiltersErrorIfActive(requestToken, result.blocker.code)
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    val owner = requestOwner
                    if (owner == null || senderFiltersRequestStillActive(requestToken, owner)) {
                        setSenderFiltersErrorIfActive(requestToken, "sender_filters_network")
                    }
                    diagnosticsLogger(
                        "store_load domain=home_search_sender_filters result=exception code=sender_filters_network " +
                            "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                    )
                }
            }
    }

    private fun observeSavedFreshness(token: Any, serverId: String?, visible: Boolean) {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        savedFreshnessObservers[token] = SavedFreshnessObserver(serverId = cleanServerId, visible = visible)
        val (effectiveServerId, effectiveVisible) = resolveSavedFreshnessScope()
        if (effectiveServerId != savedFreshnessObservedServerId) {
            savedFreshnessObservedServerId = effectiveServerId
            activeSavedFreshnessToken = null
            savedFreshnessGate.reset()
        }
        if (savedFreshnessObserveJob == null && savedFreshnessObservers.isNotEmpty()) {
            savedFreshnessObserveJob =
                scope.launch {
                    freshness.collect { event ->
                        onSavedFreshnessEvent(event)
                    }
                }
        }
        if (effectiveVisible && effectiveServerId != null) {
            savedFreshnessGate.onVisibilityChanged(visible = true, serverId = effectiveServerId)?.let {
                launchSavedFreshnessCatchUp()
            }
        }
    }

    private fun stopObservingSavedFreshness(token: Any) {
        savedFreshnessObservers.remove(token)
        if (savedFreshnessObservers.isEmpty()) {
            savedFreshnessObserveJob?.cancel()
            savedFreshnessObserveJob = null
            savedFreshnessObservedServerId = null
            activeSavedFreshnessToken = null
            savedFreshnessGate.reset()
        } else {
            val (effectiveServerId, _) = resolveSavedFreshnessScope()
            if (effectiveServerId != savedFreshnessObservedServerId) {
                savedFreshnessObservedServerId = effectiveServerId
                activeSavedFreshnessToken = null
                savedFreshnessGate.reset()
            }
        }
    }

    private fun resolveSavedFreshnessScope(): Pair<String?, Boolean> {
        val visibleServerId =
            savedFreshnessObservers.values.firstOrNull { it.visible && it.serverId != null }?.serverId
        if (visibleServerId != null) return visibleServerId to true
        val anyServerId = savedFreshnessObservers.values.firstOrNull { it.serverId != null }?.serverId
        return anyServerId to false
    }

    private fun onSavedFreshnessEvent(event: RaftFreshnessEvent) {
        val (effectiveServerId, effectiveVisible) = resolveSavedFreshnessScope()
        val targetServerId = effectiveServerId ?: savedOwner?.serverId?.value ?: return
        if (savedFreshnessGate.onEvent(event, targetServerId, visible = effectiveVisible) != null) {
            launchSavedFreshnessCatchUp()
        }
    }

    private fun launchSavedFreshnessCatchUp() {
        savedFollowed = true
        loadSaved(
            refresh = true,
            pullRefresh = false,
            silent = true,
            priority = DataRequestPriority.Background,
            forFreshness = true,
        )
    }

    private fun completeSavedFreshness(
        requestToken: Long,
        succeeded: Boolean,
        cancelled: Boolean,
    ) {
        if (activeSavedFreshnessToken != requestToken) return
        activeSavedFreshnessToken = null
        if (savedFreshnessObservers.isEmpty()) {
            savedFreshnessGate.reset()
            return
        }
        val (_, effectiveVisible) = resolveSavedFreshnessScope()
        val followUp =
            savedFreshnessGate.onCatchUpCompleted(
                succeeded = if (cancelled) false else succeeded,
                visible = if (cancelled) false else effectiveVisible,
            )
        if (followUp != null) {
            launchSavedFreshnessCatchUp()
        }
    }

    private fun loadSaved(
        refresh: Boolean,
        pullRefresh: Boolean = false,
        silent: Boolean = false,
        priority: DataRequestPriority = DataRequestPriority.Visible,
        forFreshness: Boolean = false,
        force: Boolean = false,
    ) {
        val current = _state.value.saved
        if (forFreshness) {
            if (savedJob?.isActive == true && savedJobIsRefresh) {
                activeSavedFreshnessToken = savedRequestToken
                return
            }
            if (current.loading || current.refreshing) {
                savedFreshnessGate.onCatchUpCompleted(succeeded = false, visible = false)
                return
            }
        } else if (!force && refresh && (current.loading || current.refreshing)) {
            return
        }
        if (!refresh && (current.loadingMore || !current.hasMore)) return
        savedJob?.cancel()
        if (refresh) {
            savedHydrationJob?.cancel()
            savedHydrationJob = null
            savedHydrationToken++
        }
        if (refresh && current.loadingMore) {
            _state.value = _state.value.copy(saved = current.copy(loadingMore = false))
        }
        val requestToken = ++savedRequestToken
        savedJobIsRefresh = refresh
        if (refresh && (forFreshness || savedFreshnessObservers.isNotEmpty())) {
            if (!forFreshness && !savedFreshnessGate.isInFlight()) {
                val (observedServerId, _) = resolveSavedFreshnessScope()
                savedFreshnessGate.onExternalCatchUpStarted(observedServerId ?: savedOwner?.serverId?.value)
            }
            activeSavedFreshnessToken = requestToken
        }
        val excludedMessageIds = pendingSavedUnsaves.keys.toSet()
        savedJob =
            scope.launch {
                val startedAt = TimeSource.Monotonic.markNow()
                val previous = _state.value.saved
                val refreshInPlace = refresh && (previous.loaded || previous.items.isNotEmpty())
                if (!silent) {
                    _state.value =
                        _state.value.copy(
                            saved =
                                if (refresh) {
                                    previous.copy(
                                        loading = !refreshInPlace,
                                        refreshing = refreshInPlace,
                                        pullRefreshing = refreshInPlace && pullRefresh,
                                        errorCode = null,
                                        noPermissionCode = null
                                    )
                                } else {
                                    previous.copy(pullRefreshing = false, loadingMore = true, errorCode = null, noPermissionCode = null)
                                }
                        )
                }
                var succeeded = false
                var cancelled = false
                try {
                    val session =
                        authStore.readSession() ?: run {
                            if (!silent) setSavedErrorIfActive(requestToken, "unauthenticated")
                            return@launch
                        }
                    val serverId =
                        session.currentServerId?.let(::ServerId) ?: run {
                            if (!silent) setSavedErrorIfActive(requestToken, "server_missing")
                            return@launch
                        }
                    val owner = SavedStateOwner(serverId, session.user.id)
                    if (!isActiveSavedRequest(requestToken)) return@launch
                    adoptSavedOwner(owner)
                    val coldOpen = refresh && !previous.loaded && previous.items.isEmpty()
                    var seeded = false
                    fun seedStandIn(cached: SharedHomeSavedPanelState) {
                        if (seeded || !isActiveSavedRequest(requestToken)) return
                        seeded = true
                        val overlaidCachedItems = cached.items.overlayCanonicalChannels(serverId.value)
                        synchronizeSavedOrderRanks(overlaidCachedItems, replace = true)
                        _state.value =
                            _state.value.copy(
                                saved =
                                    cached.copy(
                                        items = overlaidCachedItems.withoutSavedMessages(excludedMessageIds),
                                        totalCount = cached.totalCount.withExcludedSavedCount(overlaidCachedItems, excludedMessageIds),
                                        loaded = true,
                                        empty = overlaidCachedItems.isEmpty(),
                                        loading = false,
                                        refreshing = !silent,
                                        pullRefreshing = false,
                                        loadingMore = false,
                                        errorCode = null,
                                        noPermissionCode = null
                                    )
                            )
                    }
                    if (coldOpen) {
                        savedStateCache?.read(serverId.value, session.user.id)?.let(::seedStandIn)
                    }
                    val durableKey = if (refresh) savedStateCache?.savedList?.key(session.user.id, serverId.value, Unit) else null
                    val durableStore =
                        if (priority == DataRequestPriority.Background) savedListBackgroundStore else savedListStore
                    if (durableKey != null && durableStore != null) {
                        // Stale-while-revalidate: the stored first page (cold open only), then the network.
                        durableStore.revalidate(durableKey).collect { emission ->
                            when (emission) {
                                is RaftOfflineEmission.StandIn ->
                                    if (coldOpen) {
                                        seedStandIn(
                                            SharedHomeSavedPanelState(
                                                items = emission.value.items,
                                                totalCount = emission.value.totalCount,
                                                hasMore = emission.value.hasMore,
                                                nextOffset = emission.value.nextOffset,
                                            )
                                        )
                                    }
                                is RaftOfflineEmission.Fresh -> {
                                    succeeded = true
                                    finishSavedLoad(
                                        DataResult.Content(emission.value.toSnapshot(serverId)),
                                        refresh, owner, excludedMessageIds, requestToken, startedAt, silent
                                    )
                                }
                                is RaftOfflineEmission.Failed -> {
                                    succeeded = false
                                    finishSavedLoad(
                                        emission.result.asSavedSnapshotFailure(),
                                        refresh, owner, excludedMessageIds, requestToken, startedAt, silent
                                    )
                                }
                            }
                        }
                        return@launch
                    }
                    val result =
                        if (refresh) {
                            if (priority == DataRequestPriority.Background) {
                                savedRepository.loadInitial(serverId, HomeSavedPageSize, priority)
                            } else {
                                savedRepository.loadInitial(serverId, HomeSavedPageSize)
                            }
                        } else {
                            savedRepository.loadMore(serverId, previous.nextOffset ?: previous.items.size, HomeSavedPageSize)
                        }
                    succeeded = result is DataResult.Content || result is DataResult.Empty
                    finishSavedLoad(result, refresh, owner, excludedMessageIds, requestToken, startedAt, silent)
                } catch (cancellation: CancellationException) {
                    cancelled = true
                    throw cancellation
                } catch (_: Throwable) {
                    succeeded = false
                    val latestSaved = _state.value.saved
                    if (!silent || (!latestSaved.loaded && latestSaved.items.isEmpty())) {
                        setSavedErrorIfActive(requestToken, "saved_network")
                    }
                    diagnosticsLogger(
                        "store_load domain=saved refresh=$refresh append=${!refresh} result=exception code=saved_network " +
                            "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                    )
                } finally {
                    if (savedRequestToken == requestToken) {
                        savedJobIsRefresh = false
                    }
                    completeSavedFreshness(
                        requestToken = requestToken,
                        succeeded = succeeded,
                        cancelled = cancelled,
                    )
                }
            }
    }

    private fun finishSavedLoad(
        result: DataResult<SavedSnapshot>,
        refresh: Boolean,
        owner: SavedStateOwner,
        excludedMessageIds: Set<MessageId>,
        requestToken: Long,
        startedAt: TimeSource.Monotonic.ValueTimeMark,
        silent: Boolean = false,
    ) {
        if (isActiveSavedRequest(requestToken)) {
            if (silent && result is DataResult.Error && (_state.value.saved.loaded || _state.value.saved.items.isNotEmpty())) {
                diagnosticsLogger(
                    "store_load domain=saved refresh=$refresh append=${!refresh} silent=true " +
                        "result=${result.savedDiagnosticsResult()} durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                )
                return
            }
            applySavedResult(
                result = result,
                append = !refresh,
                owner = owner,
                excludedMessageIds = excludedMessageIds
            )
            diagnosticsLogger(
                "store_load domain=saved refresh=$refresh append=${!refresh} " +
                    "result=${result.savedDiagnosticsResult()} durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
        } else {
            diagnosticsLogger(
                "store_load domain=saved refresh=$refresh append=${!refresh} result=stale_request " +
                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
        }
    }

    private fun scheduleSearchRefresh() {
        searchDebounceJob?.cancel()
        val current = _state.value.search
        if (!current.hasMessageSearchIntent()) {
            searchDebounceJob = null
            clearMessageSearchResults()
            return
        }
        val currentKey = current.currentSearchKey(searchServerOwner?.serverId?.value ?: current.serverId)
        // Back at the search that is already shown (and not missing messages): cancel any in-flight
        // search for the abandoned words and clear "Searching…" without another round-trip (slock#20250).
        if (
            completedSearchKey != null &&
            completedSearchKey == currentKey &&
            !current.mayLackMessages &&
            current.errorCode == null &&
            current.noPermissionCode == null
        ) {
            searchDebounceJob = null
            searchJob?.cancel()
            searchJob = null
            searchRequestToken++
            if (current.loading || current.refreshing || current.querySearchPending || current.errorOnLoadMore) {
                _state.value =
                    _state.value.copy(
                        search =
                            current.copy(
                                loading = false,
                                refreshing = false,
                                querySearchPending = false,
                                errorOnLoadMore = false,
                            )
                    )
            }
            return
        }
        searchDebounceJob =
            scope.launch {
                if (searchDebounceMillis > 0) delay(searchDebounceMillis)
                runSearch(refresh = true, cancelDebounce = false)
            }
    }

    /**
     * The next page, or the same page again after a failure. When the server cannot go on with the
     * list ([SharedHomeSearchPanelState.nextPageRestartsSearch]) the same search starts over from
     * its first page (web `retrySearch` on "list_ended"); the rows stay until that page arrives.
     */
    private fun loadMoreSearch() {
        val current = _state.value.search
        if (!current.nextPageRestartsSearch) {
            runSearch(refresh = false)
        } else if (!current.loading && !current.refreshing) {
            runSearch(refresh = true)
        }
    }

    private fun runSearch(
        refresh: Boolean,
        cancelDebounce: Boolean = true,
        // A refresh of the same query and filters (page reappears, foreground, retry) reloads as
        // many rows as are shown, so a reader scrolled past the first page keeps their place
        // (nav spec §9.7 / §10.2: the Search tab keeps its results and scroll). A new query,
        // filter or sort starts from the first page.
        keepLoadedDepth: Boolean = false
    ) {
        if (cancelDebounce) {
            searchDebounceJob?.cancel()
            searchDebounceJob = null
        }
        val current = _state.value.search
        if (!current.hasMessageSearchIntent()) {
            clearMessageSearchResults()
            return
        }
        if (!refresh && (current.loadingMore || current.refreshing || !current.hasMore)) return
        searchJob?.cancel()
        val requestToken = ++searchRequestToken
        searchJob =
            scope.launch {
                val startedAt = TimeSource.Monotonic.markNow()
                val previous = _state.value.search
                // `searched` becomes true as soon as the first request starts. A filter/sort
                // change can replace that request before it has produced any rows, so using
                // `searched` as proof of visible content turns the replacement into
                // refreshing=true + loading=false + items=[], which the UI presents as an
                // empty result while the new request is still running. Only a real retained
                // snapshot qualifies for stale-while-refresh presentation.
                val refreshInPlace = refresh && previous.items.isNotEmpty()
                _state.value =
                    _state.value.copy(
                        search =
                            if (refresh) {
                                previous.copy(
                                    loading = !refreshInPlace,
                                    refreshing = refreshInPlace,
                                    querySearchPending = false,
                                    searched = true,
                                    errorCode = null,
                                    errorOnLoadMore = false,
                                    noPermissionCode = null
                                )
                            } else {
                                previous.copy(
                                    loadingMore = true,
                                    searched = true,
                                    errorCode = null,
                                    errorOnLoadMore = false,
                                    noPermissionCode = null
                                )
                            }
                    )
                var requestKey: CompletedSearchKey? = null
                try {
                    val session = authStore.readSession()
                        ?: return@launch setSearchErrorIfActive(
                            requestToken = requestToken,
                            code = "unauthenticated",
                            onLoadMore = !refresh,
                            requestKey = previous.currentSearchKey(searchServerOwner?.serverId?.value ?: previous.serverId),
                            keepLoadedDepth = keepLoadedDepth,
                        )
                    val owner = SearchServerOwner.from(session)
                        ?: return@launch setSearchErrorIfActive(
                            requestToken = requestToken,
                            code = "server_missing",
                            onLoadMore = !refresh,
                            requestKey = previous.currentSearchKey(searchServerOwner?.serverId?.value ?: previous.serverId),
                            keepLoadedDepth = keepLoadedDepth,
                        )
                    if (owner != searchServerOwner) {
                        // The server changed before its auth event reached this store: drop the
                        // previous server's state (query included); this search is abandoned.
                        val switched = searchServerOwner != null
                        adoptSearchServerOwner(owner, reload = true)
                        if (switched) return@launch
                    }
                    val serverId = owner.serverId
                    requestKey = previous.currentSearchKey(serverId.value)
                    val bounds = timeRangeBoundsProvider(previous.timeRange)
                    val senderId =
                        when {
                            !previous.selectedSenderId.isNullOrBlank() -> previous.selectedSenderId
                            previous.myMessagesOnly -> session.user.id
                            else -> null
                        }
                    val options =
                        SearchQueryOptions(
                            sort = previous.sort,
                            senderId = senderId,
                            scopes = previous.selectedScopes,
                            channelId = previous.selectedChannelId?.let(::ChannelId),
                            afterIso = bounds.afterIso,
                            beforeIso = bounds.beforeIso
                        )
                    val committedQuery = toMessageSearchQuery(previous.query)
                    val fetchPage: SearchPageFetcher = { page, limit ->
                        searchRepository.search(
                            serverId = serverId,
                            query = committedQuery,
                            offset = page.offset,
                            limit = limit,
                            options = options,
                            cursor = page.cursor
                        )
                    }
                    val nextPage = if (refresh) null else previous.nextSearchPage()
                    val networkStartedAt = TimeSource.Monotonic.markNow()
                    val result =
                        if (nextPage == null) {
                            loadSearchSnapshotToDepth(
                                depth =
                                    if (keepLoadedDepth && previous.resultQuery == committedQuery) {
                                        previous.items.size
                                    } else {
                                        0
                                    },
                                pageSize = HomeSearchPageSize,
                                fetchPage = fetchPage
                            )
                        } else {
                            fetchPage(nextPage, HomeSearchPageSize)
                        }
                    val networkMs = networkStartedAt.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
                    val latestOwner = SearchServerOwner.from(authStore.readSession())
                    if (latestOwner != owner) {
                        // A response for a server the user has left: never show it.
                        diagnosticsLogger(
                            "store_load domain=search result=stale_server serverId=${owner.serverId.value} " +
                                "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                        )
                        adoptSearchServerOwner(latestOwner, reload = true)
                    } else if (isActiveSearchRequest(requestToken)) {
                        val durationMs = startedAt.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
                        val perfResult = normalizeGlobalSearchPerfResult(result.searchDiagnosticsResult())
                        val perfMeasurement =
                            GlobalSearchPerfMeasurement(
                                generation = ++searchPerfGeneration,
                                durationMs = durationMs,
                                networkMs = networkMs,
                                refresh = refresh,
                                result = perfResult,
                                queryLength = committedQuery.length,
                            )
                        applySearchResult(
                            result = result,
                            append = !refresh,
                            byCursor = nextPage?.cursor != null && searchWalkCursorApplies(committedQuery),
                            resultQuery = committedQuery,
                            requestKey = requestKey,
                            keepLoadedDepth = keepLoadedDepth,
                            perfMeasurement = perfMeasurement,
                        )
                        diagnosticsLogger(
                            "store_load domain=search ${committedQuery.searchQueryDiagnostics()} refresh=$refresh append=${!refresh} " +
                                "result=${result.searchDiagnosticsResult()} durationMs=$durationMs"
                        )
                        perfLogger(
                            formatGlobalSearchPerfLogLine(
                                durationMs = durationMs,
                                networkMs = networkMs,
                                refresh = refresh,
                                result = perfResult,
                                queryLength = committedQuery.length,
                            )
                        )
                    } else {
                        diagnosticsLogger(
                            "store_load domain=search ${committedQuery.searchQueryDiagnostics()} refresh=$refresh append=${!refresh} result=stale_request " +
                                "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                        )
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    val durationMs = startedAt.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
                    setSearchErrorIfActive(
                        requestToken = requestToken,
                        code = "search_network",
                        onLoadMore = !refresh,
                        requestKey = requestKey ?: previous.currentSearchKey(searchServerOwner?.serverId?.value ?: previous.serverId),
                        keepLoadedDepth = keepLoadedDepth,
                    )
                    diagnosticsLogger(
                        "store_load domain=search refresh=$refresh append=${!refresh} result=exception code=search_network " +
                            "durationMs=$durationMs"
                    )
                    perfLogger(
                        formatGlobalSearchPerfLogLine(
                            durationMs = durationMs,
                            networkMs = durationMs,
                            refresh = refresh,
                            result = "exception",
                            queryLength = toMessageSearchQuery(previous.query).length,
                        )
                    )
                }
            }
    }

    private fun clearMessageSearchResults() {
        searchJob?.cancel()
        searchJob = null
        searchRequestToken++
        completedSearchKey = null
        val previous = _state.value.search
        _state.value =
            _state.value.copy(
                search =
                    previous.copy(
                        items = emptyList(),
                        totalCount = 0,
                        searched = false,
                        loading = false,
                        refreshing = false,
                        loadingMore = false,
                        querySearchPending = false,
                        empty = false,
                        hasMore = false,
                        nextOffset = null,
                        nextCursor = null,
                        tooBroad = false,
                        relevanceFallback = false,
                        searchIncomplete = false,
                        searchedThrough = null,
                        mayLackMessages = false,
                        errorCode = null,
                        errorOnLoadMore = false,
                        nextPageRestartsSearch = false,
                        noPermissionCode = null,
                        resultQuery = null,
                    )
            )
    }

    /**
     * Loads persisted search personalization at construction so the first visible
     * Search frame already projects history and frequent rows instead of
     * flashing an empty state until the async refresh lands. Both reads are
     * local (MMKV-backed on Android), so the UNDISPATCHED start normally finishes
     * inline; when the session or storage lock is held it suspends rather than
     * blocking the constructing (main) thread. A refresh that starts first
     * (OpenSearch, auth change) supersedes it. The async refresh triggered by
     * [SharedHomeSearchSavedIntent.OpenSearch] still reconciles afterwards and
     * must not clear the prewarmed rows.
     */
    private fun prewarmSearchPersonalization() {
        val repository = personalizationRepository ?: return
        val requestToken = personalizationRequestToken
        // Tracked as the personalization job so a refresh or clear() cancels it.
        personalizationJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val prewarmed =
                try {
                    val owner = currentSearchPersonalizationOwner() ?: return@launch
                    owner to repository.read(owner, nowMillis())
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    return@launch
                }
            val (owner, snapshot) = prewarmed
            if (requestToken != personalizationRequestToken) return@launch
            personalizationOwner = owner
            personalizationPrewarmedOwner = owner
            applySearchPersonalizationSnapshot(snapshot)
        }
    }

    private fun refreshSearchPersonalization() {
        val repository = personalizationRepository ?: return
        personalizationJob?.cancel()
        val requestToken = ++personalizationRequestToken
        if (personalizationPrewarmedOwner == null) {
            // No synchronously restored rows yet: keep the historical behavior of
            // showing a clean loading state until the async read completes.
            personalizationOwner = null
            _state.value =
                _state.value.copy(
                    search =
                        _state.value.search.copy(
                            personalizationLoaded = false,
                            history = emptyList(),
                            frequentEntityRanks = emptyMap(),
                        )
                )
        }
        personalizationJob =
            scope.launch {
                val owner = currentSearchPersonalizationOwner()
                if (owner == null) {
                    if (requestToken == personalizationRequestToken) {
                        // Session is gone: drop any prewarmed rows so a signed-out
                        // surface never keeps the previous account's history.
                        personalizationOwner = null
                        personalizationPrewarmedOwner = null
                        _state.value =
                            _state.value.copy(
                                search =
                                    _state.value.search.copy(
                                        personalizationLoaded = true,
                                        history = emptyList(),
                                        frequentEntityRanks = emptyMap(),
                                    )
                            )
                    }
                    return@launch
                }
                val snapshot = repository.read(owner, nowMillis())
                if (!personalizationRequestStillActive(requestToken, owner)) return@launch
                personalizationOwner = owner
                applySearchPersonalizationSnapshot(snapshot)
            }
    }

    private fun recordSuccessfulSearchOpen(intent: SharedHomeSearchSavedIntent.RecordSuccessfulSearchOpen) {
        val entityKey =
            intent.entityKind?.let { kind ->
                SearchPersonalizationEntityKey.create(kind, intent.entityId)
            }
        mutateSearchPersonalization(expectedServerId = intent.serverId) { repository, owner, timestamp ->
            repository.recordSuccessfulOpen(
                owner = owner,
                rawQuery = intent.query,
                entityKey = entityKey,
                openedAtMillis = timestamp,
            )
        }
    }

    private fun mutateSearchPersonalization(
        expectedServerId: String? = null,
        mutation: suspend (
            repository: SearchPersonalizationRepository,
            owner: SearchPersonalizationOwner,
            timestamp: Long,
        ) -> SearchPersonalizationSnapshot,
    ) {
        val repository = personalizationRepository ?: return
        val predecessor = personalizationWriteJob
        val requestToken = personalizationRequestToken
        personalizationWriteJob =
            scope.launch {
                predecessor?.join()
                val owner = currentSearchPersonalizationOwner() ?: return@launch
                if (requestToken != personalizationRequestToken) return@launch
                if (expectedServerId != null && expectedServerId.trim() != owner.serverId) {
                    diagnosticsLogger("search_personalization_write_dropped reason=server_mismatch")
                    return@launch
                }
                val snapshot = mutation(repository, owner, nowMillis())
                if (!personalizationRequestStillActive(requestToken, owner)) return@launch
                personalizationOwner = owner
                applySearchPersonalizationSnapshot(snapshot)
            }
    }

    private suspend fun currentSearchPersonalizationOwner(): SearchPersonalizationOwner? {
        val session = authStore.readSession() ?: return null
        return SearchPersonalizationOwner.create(session.currentServerId, session.user.id)
    }

    private suspend fun personalizationRequestStillActive(
        requestToken: Long,
        owner: SearchPersonalizationOwner,
    ): Boolean {
        if (requestToken != personalizationRequestToken) return false
        val currentOwner = currentSearchPersonalizationOwner()
        if (currentOwner == owner) return true
        personalizationRequestToken++
        personalizationOwner = null
        personalizationPrewarmedOwner = null
        _state.value =
            _state.value.copy(
                search =
                    _state.value.search.copy(
                        personalizationLoaded = currentOwner == null,
                        history = emptyList(),
                        frequentEntityRanks = emptyMap(),
                    )
            )
        return false
    }

    private fun applySearchPersonalizationSnapshot(snapshot: SearchPersonalizationSnapshot) {
        if (snapshot.owner != personalizationOwner) return
        val timestamp = nowMillis()
        val ranks =
            snapshot.usage.mapNotNull { (rawKey, events) ->
                val key = SearchPersonalizationEntityKey.parse(rawKey) ?: return@mapNotNull null
                val rank = searchFrequentEntityRank(events, timestamp)
                if (rank.score <= 0.0) null else key to rank
            }.toMap()
        _state.value =
            _state.value.copy(
                search =
                    _state.value.search.copy(
                        personalizationLoaded = true,
                        history = snapshot.history,
                        frequentEntityRanks = ranks,
                    )
            )
    }

    private fun isActiveSearchRequest(requestToken: Long): Boolean =
        requestToken == searchRequestToken

    private fun isActiveSavedRequest(requestToken: Long): Boolean =
        requestToken == savedRequestToken

    private fun unsave(item: InboxItem) {
        val messageId = item.savedMessageIdOrNull() ?: return
        if (messageId in pendingSavedUnsaves) return
        val owner = savedOwner ?: return
        savedJob?.cancel()
        savedJob = null
        savedRequestToken++
        val previous = _state.value.saved
        val removedIndex = previous.items.indexOfFirst { it.savedMessageIdOrNull() == messageId }
        if (removedIndex < 0) return
        val canonicalItem = previous.items[removedIndex]
        synchronizeSavedOrderRanks(previous.items, replace = false)
        val previousSyncRow =
            if (savedSyncOwner == owner) {
                savedSyncState.entries[messageId.value] ?: canonicalItem.toSyncSavedRowOrNull()
            } else {
                null
            }
        if (savedSyncOwner == owner && messageId.value in savedSyncState.entries) {
            savedSyncState = savedSyncState.copy(entries = savedSyncState.entries - messageId.value)
        }
        pendingSavedUnsaves[messageId] = PendingSavedUnsave(canonicalItem, owner, previousSyncRow)
        _state.value =
            _state.value.copy(
                saved =
                    previous.copy(
                        items = previous.items.filterNot { it.savedMessageIdOrNull() == messageId },
                        totalCount = (previous.totalCount - 1).coerceAtLeast(0),
                        empty = previous.items.size == 1,
                        loading = false,
                        refreshing = false,
                        pullRefreshing = false,
                        loadingMore = false,
                        errorCode = null,
                        noPermissionCode = null
                    )
            )
        writeSavedStateCache()
        scope.launch {
            try {
                when (savedRepository.unsaveMessage(owner.serverId, messageId)) {
                    is DataResult.Content -> {
                        completeSavedUnsave(messageId)
                        savedStateCache?.recordSavedWrite()
                        // Confirmed: the stored list loses the row too (a failed unsave leaves it).
                        savedStateCache?.savedList?.let { resource ->
                            resource.key(owner.userId, owner.serverId.value, Unit)?.let { key ->
                                resource.update(key) { record -> record.withoutMessage(messageId) }
                            }
                        }
                    }
                    is DataResult.Empty -> rollbackSavedUnsave(messageId, "saved_unsave_empty")
                    is DataResult.Error -> rollbackSavedUnsave(messageId, "saved_unsave_failed")
                    is DataResult.NoPermission -> rollbackSavedUnsave(messageId, "saved_unsave_no_permission")
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                rollbackSavedUnsave(messageId, "saved_unsave_network")
            }
        }
    }

    private suspend fun loadSearchSenderFilters(
        serverId: ServerId,
        priority: DataRequestPriority,
        currentUserId: String
    ): DataResult<List<SearchSenderFilterItem>> {
        val store = serverMembersStore
        if (store != null) {
            return when (val result = store.refreshMembers(serverId, priority)) {
                is DataResult.Content ->
                    DataResult.Content(
                        store.currentServerMembers(serverId)
                            .toSearchSenderFilters(currentUserId, serverId)
                    )
                is DataResult.Empty -> DataResult.Empty(result.reason)
                is DataResult.Error -> DataResult.Error(result.error)
                is DataResult.NoPermission -> DataResult.NoPermission(result.blocker)
            }
        }
        return when (val result = memberRepository?.getMembers(priority, serverId)) {
            is DataResult.Content ->
                DataResult.Content(result.data.members.toSearchSenderFilters(currentUserId, serverId))
            is DataResult.Empty -> DataResult.Empty(result.reason)
            is DataResult.Error -> DataResult.Error(result.error)
            is DataResult.NoPermission -> DataResult.NoPermission(result.blocker)
            null -> DataResult.Error(ScreenError(code = "members_unavailable", retryable = false))
        }
    }

    private fun applySavedResult(
        result: DataResult<SavedSnapshot>,
        append: Boolean,
        owner: SavedStateOwner,
        excludedMessageIds: Set<MessageId>
    ) {
        adoptSavedOwner(owner)
        val current = _state.value.saved
        _state.value =
            _state.value.copy(
                saved =
                    when (result) {
                        is DataResult.Content -> {
                            val pageItems: List<InboxItem> =
                                result.data.items.overlayCanonicalChannels(owner.serverId.value)
                            synchronizeSavedOrderRanks(pageItems, replace = !append)
                            val visiblePageItems = pageItems.withoutSavedMessages(excludedMessageIds)
                            val items =
                                if (append) {
                                    (current.items + visiblePageItems).distinctBy { item: InboxItem -> item.key }
                                } else {
                                    visiblePageItems
                                }
                            val nextState =
                                current.copy(
                                    items = items,
                                    totalCount = result.data.totalCount.withExcludedSavedCount(pageItems, excludedMessageIds),
                                    hasMore = result.data.hasMore,
                                    nextOffset = result.data.nextOffset,
                                    loaded = true,
                                    empty = items.isEmpty(),
                                    loading = false,
                                    refreshing = false,
                                    pullRefreshing = false,
                                    loadingMore = false,
                                    errorCode = null,
                                    noPermissionCode = null
                                )
                            seedSavedSyncStateFromLoad(owner = owner, items = items, append = append, hasMore = result.data.hasMore)
                            savedStateCache?.write(owner.serverId.value, owner.userId, nextState)
                            nextState
                        }
                        is DataResult.Empty ->
                            current.copy(
                                items = if (append) current.items else emptyList(),
                                loaded = true,
                                empty = !append,
                                hasMore = false,
                                nextOffset = null,
                                loading = false,
                                refreshing = false,
                                pullRefreshing = false,
                                loadingMore = false,
                                errorCode = null,
                                noPermissionCode = null
                            ).also { nextState ->
                                if (!append && pendingSavedUnsaves.isEmpty()) clearSavedOrderRanks()
                                seedSavedSyncStateFromLoad(
                                    owner = owner,
                                    items = nextState.items,
                                    append = append,
                                    hasMore = false,
                                )
                                savedStateCache?.write(owner.serverId.value, owner.userId, nextState)
                            }
                        is DataResult.Error ->
                            current.copy(
                                loading = false,
                                refreshing = false,
                                pullRefreshing = false,
                                loadingMore = false,
                                errorCode = result.error.code,
                                noPermissionCode = null
                            )
                        is DataResult.NoPermission ->
                            current.copy(
                                loading = false,
                                refreshing = false,
                                pullRefreshing = false,
                                loadingMore = false,
                                errorCode = null,
                                noPermissionCode = result.blocker.code
                            ).also {
                                savedStateCache?.clear(owner.serverId.value, owner.userId)
                            }
                    }
            )
    }

    private fun applySearchResult(
        result: DataResult<SearchSnapshot>,
        append: Boolean,
        /** The page was asked for by the server's cursor, not by offset. */
        byCursor: Boolean,
        resultQuery: String,
        requestKey: CompletedSearchKey? = null,
        keepLoadedDepth: Boolean = false,
        perfMeasurement: GlobalSearchPerfMeasurement? = null,
    ) {
        val current = _state.value.search
        val updated =
            when (result) {
                is DataResult.Content -> {
                    completedSearchKey = requestKey
                    val searchServerId = searchServerOwner?.serverId?.value ?: current.serverId
                    val pageItems: List<InboxItem> =
                        result.data.items.overlayCanonicalChannels(searchServerId)
                    val items =
                        if (append) {
                            (current.items + pageItems).distinctBy { item: InboxItem -> item.key }
                        } else {
                            // RFC 077: a re-run hit without `delegatedBy` keeps the known label.
                            pageItems.withKnownLatestDelegatedLabelsFrom(current.items)
                        }
                    current.copy(
                        items = items,
                        totalCount = result.data.totalCount,
                        hasMore = result.data.hasMore,
                        nextOffset = result.data.nextOffset,
                        nextCursor = result.data.nextCursor,
                        tooBroad = result.data.tooBroad,
                        relevanceFallback = result.data.relevanceFallback,
                        searchIncomplete = result.data.incomplete,
                        searchedThrough = result.data.searchedThrough,
                        // What an earlier page may lack no later page brings (slock#20250).
                        mayLackMessages =
                            if (append) {
                                current.mayLackMessages || result.data.mayLackMessages
                            } else {
                                result.data.mayLackMessages
                            },
                        searched = true,
                        empty = items.isEmpty(),
                        loading = false,
                        refreshing = false,
                        loadingMore = false,
                        querySearchPending = false,
                        resultQuery = resultQuery,
                        errorCode = null,
                        errorOnLoadMore = false,
                        nextPageRestartsSearch = false,
                        noPermissionCode = null
                    )
                }
                is DataResult.Empty -> {
                    completedSearchKey = requestKey
                    current.copy(
                        items = if (append) current.items else emptyList(),
                        totalCount = if (append) current.totalCount else 0,
                        searched = true,
                        empty = !append,
                        hasMore = false,
                        nextOffset = null,
                        nextCursor = null,
                        tooBroad = false,
                        relevanceFallback = false,
                        searchIncomplete = false,
                        searchedThrough = null,
                        mayLackMessages = if (append) current.mayLackMessages else false,
                        loading = false,
                        refreshing = false,
                        loadingMore = false,
                        querySearchPending = false,
                        resultQuery = resultQuery,
                        errorCode = null,
                        errorOnLoadMore = false,
                        nextPageRestartsSearch = false,
                        noPermissionCode = null
                    )
                }
                is DataResult.Error -> {
                    val isSameCompletedSearch = requestKey != null && requestKey == completedSearchKey
                    val preserveMayLackResults =
                        !append && !current.keepsEndedList() && isSameCompletedSearch && current.mayLackMessages && current.items.isNotEmpty()
                    val preserveInPlaceRefreshResults =
                        !append && !current.keepsEndedList() && keepLoadedDepth && isSameCompletedSearch && current.items.isNotEmpty()
                    when {
                        // Asked for again only because they may lack messages: keep the shown results
                        // and their note without surfacing a failure banner (slock#20250).
                        preserveMayLackResults ->
                            current.copy(
                                loading = false,
                                refreshing = false,
                                loadingMore = false,
                                querySearchPending = false,
                            )
                        append || current.keepsEndedList() || preserveInPlaceRefreshResults ->
                            current.copy(
                                searched = true,
                                loading = false,
                                refreshing = false,
                                loadingMore = false,
                                querySearchPending = false,
                                errorCode = result.error.code,
                                errorSequence = current.errorSequence + 1L,
                                errorOnLoadMore = append || current.keepsEndedList(),
                                // A failed first page leaves the ended list on screen: it is still ended.
                                nextPageRestartsSearch =
                                    if (append) {
                                        byCursor && isSearchListEndedByCursorPage(result.error.code)
                                    } else {
                                        current.nextPageRestartsSearch
                                    },
                                noPermissionCode = null
                            )
                        else -> {
                            // What is still shown was found by the search before this one; clear it so
                            // stale messages never stay visible beside other matched groups (slock#20250).
                            completedSearchKey = null
                            current.copy(
                                items = emptyList(),
                                totalCount = 0,
                                searched = true,
                                empty = false,
                                hasMore = false,
                                nextOffset = null,
                                nextCursor = null,
                                tooBroad = false,
                                relevanceFallback = false,
                                searchIncomplete = false,
                                searchedThrough = null,
                                mayLackMessages = false,
                                loading = false,
                                refreshing = false,
                                loadingMore = false,
                                querySearchPending = false,
                                errorCode = result.error.code,
                                errorSequence = current.errorSequence + 1L,
                                errorOnLoadMore = false,
                                nextPageRestartsSearch = false,
                                noPermissionCode = null,
                                resultQuery = null,
                            )
                        }
                    }
                }
                is DataResult.NoPermission -> {
                    if (!append) completedSearchKey = null
                    current.copy(
                        items = if (append) current.items else emptyList(),
                        totalCount = if (append) current.totalCount else 0,
                        searched = true,
                        empty = false,
                        hasMore = if (append) current.hasMore else false,
                        nextOffset = if (append) current.nextOffset else null,
                        nextCursor = if (append) current.nextCursor else null,
                        tooBroad = if (append) current.tooBroad else false,
                        relevanceFallback = if (append) current.relevanceFallback else false,
                        searchIncomplete = if (append) current.searchIncomplete else false,
                        searchedThrough = if (append) current.searchedThrough else null,
                        mayLackMessages = if (append) current.mayLackMessages else false,
                        loading = false,
                        refreshing = false,
                        loadingMore = false,
                        querySearchPending = false,
                        errorCode = null,
                        errorOnLoadMore = false,
                        nextPageRestartsSearch = if (append) current.nextPageRestartsSearch else false,
                        noPermissionCode = result.blocker.code,
                        resultQuery = if (append) current.resultQuery else null,
                    )
                }
            }
        _state.value =
            _state.value.copy(
                search =
                    if (perfMeasurement != null) {
                        updated.copy(lastSearchPerf = perfMeasurement)
                    } else {
                        updated
                    }
            )
    }

    private fun setSavedError(code: String) {
        _state.value =
            _state.value.copy(
                saved = _state.value.saved.copy(loading = false, refreshing = false, pullRefreshing = false, loadingMore = false, errorCode = code)
            )
    }

    private fun setSavedErrorIfActive(
        requestToken: Long,
        code: String
    ) {
        if (isActiveSavedRequest(requestToken)) {
            setSavedError(code)
        }
    }

    private fun setSearchError(
        code: String,
        onLoadMore: Boolean = false,
        requestKey: CompletedSearchKey? = null,
        keepLoadedDepth: Boolean = false,
    ) {
        val current = _state.value.search
        val isSameCompletedSearch = requestKey != null && requestKey == completedSearchKey
        val preserveMayLackResults =
            !onLoadMore && !current.keepsEndedList() && isSameCompletedSearch && current.mayLackMessages && current.items.isNotEmpty()
        val preserveInPlaceRefreshResults =
            !onLoadMore && !current.keepsEndedList() && keepLoadedDepth && isSameCompletedSearch && current.items.isNotEmpty()
        val nextSearch =
            when {
                preserveMayLackResults ->
                    current.copy(
                        loading = false,
                        refreshing = false,
                        loadingMore = false,
                        querySearchPending = false,
                    )
                onLoadMore || current.keepsEndedList() || preserveInPlaceRefreshResults ->
                    current.copy(
                        loading = false,
                        refreshing = false,
                        loadingMore = false,
                        querySearchPending = false,
                        searched = true,
                        errorCode = code,
                        errorSequence = current.errorSequence + 1L,
                        errorOnLoadMore = onLoadMore || current.keepsEndedList(),
                    )
                else -> {
                    completedSearchKey = null
                    current.copy(
                        items = emptyList(),
                        totalCount = 0,
                        loading = false,
                        refreshing = false,
                        loadingMore = false,
                        querySearchPending = false,
                        searched = true,
                        empty = false,
                        hasMore = false,
                        nextOffset = null,
                        nextCursor = null,
                        tooBroad = false,
                        relevanceFallback = false,
                        searchIncomplete = false,
                        searchedThrough = null,
                        mayLackMessages = false,
                        errorCode = code,
                        errorSequence = current.errorSequence + 1L,
                        errorOnLoadMore = false,
                        nextPageRestartsSearch = false,
                        noPermissionCode = null,
                        resultQuery = null,
                    )
                }
            }
        _state.value = _state.value.copy(search = nextSearch)
    }

    private fun setSearchErrorIfActive(
        requestToken: Long,
        code: String,
        onLoadMore: Boolean = false,
        requestKey: CompletedSearchKey? = null,
        keepLoadedDepth: Boolean = false,
    ) {
        if (isActiveSearchRequest(requestToken)) {
            setSearchError(code, onLoadMore = onLoadMore, requestKey = requestKey, keepLoadedDepth = keepLoadedDepth)
        }
    }

    private fun setSenderFiltersError(code: String) {
        _state.value =
            _state.value.copy(
                search =
                    _state.value.search.copy(
                        senderFiltersLoading = false,
                        senderFiltersErrorCode = code
                    )
            )
    }

    private fun setSenderFiltersErrorIfActive(
        requestToken: Long,
        code: String,
    ) {
        if (requestToken == senderFiltersRequestToken) {
            setSenderFiltersError(code)
        }
    }

    private suspend fun senderFiltersRequestStillActive(
        requestToken: Long,
        owner: SenderFiltersOwner,
    ): Boolean {
        if (requestToken != senderFiltersRequestToken) {
            diagnosticsLogger(
                "sender_filters_stale_discard reason=request_token " +
                    "serverId=${owner.serverId.value}"
            )
            return false
        }
        val currentSession = authStore.readSession()
        val currentOwner =
            currentSession?.currentServerId?.let(::ServerId)?.let { serverId ->
                SenderFiltersOwner(serverId = serverId, principalId = currentSession.user.id)
            }
        if (currentOwner == owner) return true
        senderFiltersOwner = null
        _state.value =
            _state.value.copy(
                search =
                    _state.value.search.copy(
                        senderFilters = emptyList(),
                        senderFiltersLoading = false,
                        senderFiltersErrorCode = null,
                    )
            )
        diagnosticsLogger(
            "sender_filters_stale_discard reason=owner_changed " +
                "serverId=${owner.serverId.value}"
        )
        return false
    }

    private fun adoptSavedOwner(owner: SavedStateOwner) {
        if (savedOwner != owner) {
            pendingSavedUnsaves.clear()
            clearSavedOrderRanks()
            savedOwner = owner
        }
        if (savedSyncOwner != owner) {
            savedHydrationJob?.cancel()
            savedHydrationJob = null
            savedHydrationToken++
            savedSyncOwner = owner
            savedSyncState = createSavedMessageSyncState(needsSnapshot = true)
            savedSyncCompleteSnapshot = false
        }
    }

    private fun seedSavedSyncStateFromLoad(
        owner: SavedStateOwner,
        items: List<InboxItem>,
        append: Boolean,
        hasMore: Boolean,
    ) {
        savedSyncOwner = owner
        val rows = items.mapNotNull { it.toSyncSavedRowOrNull() }
        if (!hasMore) {
            savedSyncState = applySavedMessageSnapshot(savedSyncState, rows)
            savedSyncCompleteSnapshot = true
        } else if (!append) {
            savedSyncState = createSavedMessageSyncState(initialEntries = rows, needsSnapshot = true)
            savedSyncCompleteSnapshot = false
        } else {
            val merged = LinkedHashMap(savedSyncState.entries)
            for (row in rows) {
                merged[row.messageId] = row
            }
            savedSyncState = SavedMessageSyncState(entries = merged, needsSnapshot = true)
            savedSyncCompleteSnapshot = false
        }
    }

    private fun completeSavedUnsave(messageId: MessageId) {
        pendingSavedUnsaves.remove(messageId) ?: return
        savedOrderRanks.remove(messageId)
        normalizeSavedOrderRanksIfSettled()
        writeSavedStateCache()
    }

    private fun rollbackSavedUnsave(messageId: MessageId, code: String) {
        val mutation = pendingSavedUnsaves.remove(messageId) ?: return
        if (savedOwner != mutation.owner) return
        if (savedSyncOwner == mutation.owner && mutation.syncRow != null) {
            savedSyncState = savedSyncState.copy(entries = savedSyncState.entries + (mutation.syncRow.messageId to mutation.syncRow))
        }
        savedRequestToken++
        savedJob?.cancel()
        savedJob = null
        val current = _state.value.saved
        val restored = current.items.none { it.savedMessageIdOrNull() == messageId }
        val items =
            if (restored) {
                (current.items + mutation.item).sortedBySavedOrderRank()
                    .overlayCanonicalChannels(mutation.owner.serverId.value)
            } else {
                current.items
            }
        _state.value =
            _state.value.copy(
                saved =
                    current.copy(
                        items = items,
                        totalCount = if (restored) current.totalCount + 1 else current.totalCount,
                        empty = items.isEmpty(),
                        loading = false,
                        refreshing = false,
                        pullRefreshing = false,
                        loadingMore = false,
                        errorCode = code,
                        noPermissionCode = null
                    )
            )
        writeSavedStateCache()
        normalizeSavedOrderRanksIfSettled()
    }

    private fun synchronizeSavedOrderRanks(
        items: List<InboxItem>,
        replace: Boolean
    ) {
        if (replace && pendingSavedUnsaves.isEmpty()) clearSavedOrderRanks()
        items.forEach { item ->
            val messageId = item.savedMessageIdOrNull() ?: return@forEach
            if (messageId !in savedOrderRanks) {
                savedOrderRanks[messageId] = nextSavedOrderRank++
            }
        }
    }

    private fun List<InboxItem>.sortedBySavedOrderRank(): List<InboxItem> =
        withIndex()
            .sortedWith(
                compareBy<IndexedValue<InboxItem>> {
                    it.value.savedMessageIdOrNull()?.let(savedOrderRanks::get) ?: Long.MAX_VALUE
                }.thenBy { it.index }
            ).map { it.value }

    private fun normalizeSavedOrderRanksIfSettled() {
        if (pendingSavedUnsaves.isEmpty()) {
            val items = _state.value.saved.items
            clearSavedOrderRanks()
            synchronizeSavedOrderRanks(items, replace = false)
        }
    }

    private fun clearSavedOrderRanks() {
        savedOrderRanks.clear()
        nextSavedOrderRank = 0L
    }

    private fun writeSavedStateCache() {
        val owner = savedOwner ?: return
        savedStateCache?.write(owner.serverId.value, owner.userId, _state.value.saved)
    }
}

private data class SavedStateOwner(
    val serverId: ServerId,
    val userId: String
)

private data class SenderFiltersOwner(
    val serverId: ServerId,
    val principalId: String,
)

/** The server + principal every Search result (messages, sender filters, filters) belongs to. */
private data class SearchServerOwner(
    val serverId: ServerId,
    val principalId: String,
) {
    companion object {
        fun from(session: StoredAuthSession?): SearchServerOwner? {
            val serverId = session?.currentServerId?.trim()?.takeIf { it.isNotBlank() } ?: return null
            val principalId = session.user.id.trim().takeIf { it.isNotBlank() } ?: return null
            return SearchServerOwner(ServerId(serverId), principalId)
        }
    }
}

private data class PendingSavedUnsave(
    val item: InboxItem,
    val owner: SavedStateOwner,
    val syncRow: RaftSyncSavedMessageRow? = null,
)

private fun InboxItem.toSyncSavedRowOrNull(): RaftSyncSavedMessageRow? {
    val msgId = savedMessageIdOrNull()?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val chId = channelId.value.trim().takeIf { it.isNotEmpty() } ?: return null
    val savedAtValue = savedAt?.trim()?.takeIf { it.isNotEmpty() } ?: lastMessageAt?.trim().orEmpty()
    return RaftSyncSavedMessageRow(
        messageId = msgId,
        channelId = chId,
        savedAt = savedAtValue,
    )
}

private fun List<InboxItem>.sortedCanonicalSaved(
    syncEntries: Map<String, RaftSyncSavedMessageRow>,
): List<InboxItem> =
    sortedWith { a, b ->
        val aId = a.savedMessageIdOrNull()?.value.orEmpty()
        val bId = b.savedMessageIdOrNull()?.value.orEmpty()
        val aRow = syncEntries[aId] ?: RaftSyncSavedMessageRow(aId, a.channelId.value, a.savedAt ?: a.lastMessageAt.orEmpty())
        val bRow = syncEntries[bId] ?: RaftSyncSavedMessageRow(bId, b.channelId.value, b.savedAt ?: b.lastMessageAt.orEmpty())
        compareSavedMessageRows(aRow, bRow)
    }

private fun List<InboxItem>.withoutSavedMessages(messageIds: Set<MessageId>): List<InboxItem> =
    if (messageIds.isEmpty()) this else filterNot { it.savedMessageIdOrNull() in messageIds }

private fun Int.withExcludedSavedCount(
    items: List<InboxItem>,
    messageIds: Set<MessageId>
): Int {
    if (messageIds.isEmpty()) return this
    val excludedCount = items.mapNotNull { it.savedMessageIdOrNull() }.toSet().count { it in messageIds }
    return (this - excludedCount).coerceAtLeast(0)
}

private fun DataResult<SavedListRecord>.asSavedSnapshotFailure(): DataResult<SavedSnapshot> =
    when (this) {
        is DataResult.Content -> DataResult.Error(ScreenError(code = "saved_unexpected_content", retryable = true))
        is DataResult.Empty -> DataResult.Empty(reason)
        is DataResult.Error -> DataResult.Error(error)
        is DataResult.NoPermission -> DataResult.NoPermission(blocker)
    }

/**
 * The Saved list last shown, per (server, user): the in-memory copy a re-opened panel starts from (with its
 * optimistic unsaves). [savedList] is the durable offline resource behind it (first page per user + server,
 * [SavedListResourceSpec]) so a cold start or an offline open still shows the list; it is wiped with every
 * other offline resource on auth-terminal cleanup, not by [clear] (a session reset / server switch).
 */
class SharedHomeSavedStateCache @RaftCoreInternalApi constructor(
    @RaftCoreInternalApi val savedList: RaftOfflineResource<Unit, SavedListRecord>?,
    private val channelEntityStore: SharedChannelEntityStore? = null,
) {
    constructor() : this(null, null)

    private var ownerKey: String? = null
    private var state: SharedHomeSavedPanelState? = null
    private val _writeRevision = MutableStateFlow(0L)

    /**
     * Bumped for every save or unsave the server accepted (web savedStore `writeRevision`): Activity's
     * Saved filter, which lists the threads followed through a save, reloads on it.
     */
    val writeRevision: StateFlow<Long> = _writeRevision.asStateFlow()

    fun recordSavedWrite() {
        _writeRevision.value += 1
    }

    fun read(serverId: String, userId: String): SharedHomeSavedPanelState? {
        val cached = state.takeIf { ownerKey == savedStateCacheKey(serverId, userId) } ?: return null
        val entityState = channelEntityStore?.state?.value ?: return cached
        if (cached.items.isEmpty() || entityState.isEmpty()) {
            return cached
        }
        var changed = false
        val mapped =
            cached.items.map { item ->
                val patched = item.withCanonicalChannelEntities(serverId, entityState)
                if (patched !== item) changed = true
                patched
            }
        return if (changed) cached.copy(items = mapped) else cached
    }

    fun write(serverId: String, userId: String?, state: SharedHomeSavedPanelState) {
        if (!state.loaded) return
        val resolvedUserId = userId?.takeIf { it.isNotBlank() } ?: return
        ownerKey = savedStateCacheKey(serverId, resolvedUserId)
        this.state =
            state.copy(
                loading = false,
                refreshing = false,
                pullRefreshing = false,
                loadingMore = false,
                errorCode = null,
                noPermissionCode = null
            )
    }

    /**
     * A confirmed unsave (the server answered): the row leaves the in-memory copy and the stored list. Not
     * called for a failed unsave, so the stored list keeps the row.
     */
    suspend fun recordMessageUnsaved(serverId: String, userId: String, messageId: MessageId) {
        val current = state
        if (current != null && ownerKey == savedStateCacheKey(serverId, userId)) {
            val remaining = current.items.filterNot { it.savedMessageIdOrNull() == messageId }
            if (remaining.size != current.items.size) {
                state =
                    current.copy(
                        items = remaining,
                        totalCount = (current.totalCount - (current.items.size - remaining.size)).coerceAtLeast(0),
                        empty = remaining.isEmpty(),
                    )
            }
        }
        val resource = savedList ?: return
        val key = resource.key(accountId = userId, serverId = serverId, params = Unit) ?: return
        resource.update(key) { record -> record.withoutMessage(messageId) }
    }

    fun clear() {
        ownerKey = null
        state = null
    }

    fun clear(serverId: String, userId: String) {
        if (ownerKey == savedStateCacheKey(serverId, userId)) {
            clear()
        }
    }
}

/** The stored Saved list: the first page as the panel showed it (`GET channels/saved`). */
@Serializable
@RaftCoreInternalApi data class SavedListRecord(
    val items: List<InboxItem>,
    val totalCount: Int,
    val hasMore: Boolean,
    val nextOffset: Int? = null,
) {
    fun withoutMessage(messageId: MessageId): SavedListRecord {
        val remaining = items.filterNot { it.savedMessageIdOrNull() == messageId }
        if (remaining.size == items.size) return this
        return copy(items = remaining, totalCount = (totalCount - (items.size - remaining.size)).coerceAtLeast(0))
    }

    fun toSnapshot(serverId: ServerId): SavedSnapshot =
        SavedSnapshot(
            server = ServerSummary(id = serverId, name = ""),
            items = items,
            totalCount = totalCount,
            hasMore = hasMore,
            nextOffset = nextOffset,
        )
}

@RaftCoreInternalApi fun SavedSnapshot.toSavedListRecord(): SavedListRecord =
    SavedListRecord(items = items, totalCount = totalCount, hasMore = hasMore, nextOffset = nextOffset)

/**
 * The Saved list as an offline resource: one value per user + server (the panel's first page), kept until
 * replaced or wiped (it is the user's own bookmarks, always shown as a refreshing stand-in), at most
 * [SavedListMaxServersPerAccount] servers per account.
 */
@RaftCoreInternalApi val SavedListResourceSpec: RaftOfflineResourceSpec<Unit, SavedListRecord> =
    RaftOfflineResourceSpec(
        name = "saved_list",
        version = 1,
        serializer = SavedListRecord.serializer(),
        paramsId = { "" },
        maxEntriesPerAccount = SavedListMaxServersPerAccount,
        maxBytesPerEntry = 4 * 1024 * 1024,
        fit = { record ->
            if (record.items.size <= HomeSavedPageSize) {
                record
            } else {
                // A list grown by load-more keeps its first page; the rest continues from the row count.
                record.copy(items = record.items.take(HomeSavedPageSize), hasMore = true, nextOffset = null)
            }
        },
    )

@RaftCoreInternalApi const val SavedListMaxServersPerAccount = 8

private fun savedStateCacheKey(serverId: String, userId: String): String =
    "${serverId.trim()}:${userId.trim()}"

private fun DataResult<List<SearchSenderFilterItem>>.senderFiltersDiagnosticsResult(): String =
    when (this) {
        is DataResult.Content -> "content filters=${data.size}"
        is DataResult.Empty -> "empty code=${reason.name}"
        is DataResult.Error -> "error code=${error.code}"
        is DataResult.NoPermission -> "no_permission code=${blocker.code}"
    }

private fun DataResult<MemberSnapshot>.memberDiagnosticsResult(): String =
    when (this) {
        is DataResult.Content -> "content members=${data.members.size}"
        is DataResult.Empty -> "empty code=${reason.name}"
        is DataResult.Error -> "error code=${error.code}"
        is DataResult.NoPermission -> "no_permission code=${blocker.code}"
    }

private fun DataResult<SavedSnapshot>.savedDiagnosticsResult(): String =
    when (this) {
        is DataResult.Content -> "content items=${data.items.size} total=${data.totalCount}"
        is DataResult.Empty -> "empty code=${reason.name}"
        is DataResult.Error -> "error code=${error.code}"
        is DataResult.NoPermission -> "no_permission code=${blocker.code}"
    }

private fun DataResult<SearchSnapshot>.searchDiagnosticsResult(): String =
    when (this) {
        is DataResult.Content -> "content items=${data.items.size} total=${data.totalCount}"
        is DataResult.Empty -> "empty code=${reason.name}"
        is DataResult.Error -> "error code=${error.code}"
        is DataResult.NoPermission -> "no_permission code=${blocker.code}"
    }

private fun String.searchQueryDiagnostics(): String {
    val trimmed = trim()
    val wordCount =
        trimmed
            .split(Regex("\\s+"))
            .count { it.isNotBlank() }
    return "queryLen=${trimmed.length} queryWords=$wordCount"
}

class SharedHomeSearchSavedViewModel(
    authStore: RaftAuthSessionStore,
    savedRepository: SavedRepository,
    searchRepository: SearchRepository,
    memberRepository: MemberRepository? = null,
    serverMembersStore: SharedServerMembersStore? = null,
    savedStateCache: SharedHomeSavedStateCache? = null,
    timeRangeBoundsProvider: (SearchTimeRange) -> SearchIsoBounds = { SearchIsoBounds() },
    readReceiptCoordinator: ReadReceiptCoordinator? = null,
    readReceiptOwnerFactory: ((String, String) -> ReadReceiptOwner)? = null,
    diagnosticsLogger: (String) -> Unit = {},
    private val onStoreReady: ((SharedHomeSearchSavedStore) -> () -> Unit)? = null,
    channelEntityStore: SharedChannelEntityStore? = null,
) : ViewModel() {
    private var unregisterStore: (() -> Unit)? = null
    private val storeDelegate =
        lazy {
            SharedHomeSearchSavedStore(
                authStore = authStore,
                savedRepository = savedRepository,
                searchRepository = searchRepository,
                memberRepository = memberRepository,
                serverMembersStore = serverMembersStore,
                savedStateCache = savedStateCache,
                scope = viewModelScope,
                timeRangeBoundsProvider = timeRangeBoundsProvider,
                readReceiptCoordinator = readReceiptCoordinator,
                readReceiptOwnerFactory = readReceiptOwnerFactory,
                diagnosticsLogger = diagnosticsLogger,
                personalizationRepository =
                    PersistentSearchPersonalizationRepository(raftSharedPreferenceStore()),
                channelEntityStore = channelEntityStore,
            ).also { created ->
                unregisterStore = onStoreReady?.invoke(created)
            }
        }
    private val store: SharedHomeSearchSavedStore by storeDelegate
    val state: StateFlow<SharedHomeSearchSavedState>
        get() = store.state

    fun dispatch(intent: SharedHomeSearchSavedIntent) {
        store.dispatch(intent)
    }

    override fun onCleared() {
        unregisterStore?.invoke()
        unregisterStore = null
        if (storeDelegate.isInitialized()) {
            store.clear()
        }
        super.onCleared()
    }
}

data class SharedHomeSearchSavedState(
    val saved: SharedHomeSavedPanelState = SharedHomeSavedPanelState(),
    val search: SharedHomeSearchPanelState = SharedHomeSearchPanelState()
)

data class SharedHomeSavedPanelState(
    val items: List<InboxItem> = emptyList(),
    val totalCount: Int = 0,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val pullRefreshing: Boolean = false,
    val loadingMore: Boolean = false,
    val empty: Boolean = false,
    val hasMore: Boolean = false,
    val nextOffset: Int? = null,
    val errorCode: String? = null,
    val noPermissionCode: String? = null
)

data class SharedHomeSearchPanelState(
    // The server the server-scoped parts of this state (message rows, sender filters, channel and
    // sender selections) belong to. Hosts scope their local candidates (Home channels/DMs) to it.
    val serverId: String? = null,
    val query: String = "",
    val sort: SearchSort = SearchSort.Relevance,
    val timeRange: SearchTimeRange = SearchTimeRange.Any,
    val myMessagesOnly: Boolean = false,
    /** The one sender filter (web `senderId`); choosing another sender replaces it. */
    val selectedSenderId: String? = null,
    val selectedScopes: List<SearchScope> = emptyList(),
    val senderFilters: List<SearchSenderFilterItem> = emptyList(),
    val senderFiltersLoading: Boolean = false,
    val senderFiltersErrorCode: String? = null,
    val selectedChannelId: String? = null,
    val items: List<InboxItem> = emptyList(),
    val totalCount: Int = 0,
    val searched: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val querySearchPending: Boolean = false,
    val loadingMore: Boolean = false,
    val empty: Boolean = false,
    val hasMore: Boolean = false,
    val nextOffset: Int? = null,
    /** Server walk cursor for the next page (recent-sort text search); preferred over [nextOffset]. */
    val nextCursor: String? = null,
    /** Last page's `relaxedSkipped: "too_broad"` (web `continuation.tooBroad`): explains an empty result. */
    val tooBroad: Boolean = false,
    /** Last page's `relevanceFallback: "too_broad"` (web `continuation.relevanceFallback`): sorted newest first. */
    val relevanceFallback: Boolean = false,
    /**
     * The last page stopped at the server's scan budget with a cursor to continue from (web
     * `searchIncomplete`): what is shown is not every match, and "Continue searching" reads on.
     */
    val searchIncomplete: Boolean = false,
    /** With [searchIncomplete]: the oldest message time the walk read (ISO; web `searchedThrough`). */
    val searchedThrough: String? = null,
    /**
     * At least one page of these results came with `mayLackMessages: true` (`slock#20250`/`#20255`):
     * the search index is catching up, so more messages may match. Stays true across later pages
     * of the same search and resets on a new search.
     */
    val mayLackMessages: Boolean = false,
    val errorCode: String? = null,
    val errorSequence: Long = 0L,
    val errorOnLoadMore: Boolean = false,
    /**
     * The server cannot go on with the list shown (web "list_ended"): [SharedHomeSearchSavedIntent.LoadMoreSearch]
     * searches again from the first page, and the panel goes back to the top.
     */
    val nextPageRestartsSearch: Boolean = false,
    val noPermissionCode: String? = null,
    val resultQuery: String? = null,
    val personalizationLoaded: Boolean = false,
    val history: List<String> = emptyList(),
    val frequentEntityRanks: Map<SearchPersonalizationEntityKey, SearchFrequentEntityRank> = emptyMap(),
    val lastSearchPerf: GlobalSearchPerfMeasurement? = null,
)

private data class CompletedSearchKey(
    val serverId: String?,
    val committedQuery: String,
    val sort: SearchSort,
    val timeRange: SearchTimeRange,
    val myMessagesOnly: Boolean,
    val selectedSenderId: String?,
    val selectedScopes: List<SearchScope>,
    val selectedChannelId: String?,
)

private fun SharedHomeSearchPanelState.currentSearchKey(serverId: String? = this.serverId): CompletedSearchKey =
    CompletedSearchKey(
        serverId = serverId,
        committedQuery = toMessageSearchQuery(query),
        sort = sort,
        timeRange = timeRange,
        myMessagesOnly = myMessagesOnly,
        selectedSenderId = selectedSenderId,
        selectedScopes = selectedScopes,
        selectedChannelId = selectedChannelId,
    )

/**
 * Rows of a list the server cannot go on with are still shown, so a first page that fails is said
 * below them, where loading more starts the search over.
 */
private fun SharedHomeSearchPanelState.keepsEndedList(): Boolean = nextPageRestartsSearch && items.isNotEmpty()

@RaftCoreInternalApi fun SharedHomeSearchPanelState.hasMessageSearchIntent(): Boolean =
    toMessageSearchQuery(query).isNotBlank() ||
        myMessagesOnly ||
        !selectedSenderId.isNullOrBlank() ||
        selectedScopes.isNotEmpty() ||
        !selectedChannelId.isNullOrBlank() ||
        timeRange != SearchTimeRange.Any

/**
 * Where a search page starts: the server's walk [cursor] when the previous page gave one, else
 * the row [offset] (web `loadMoreResults`: "a cursor continues exactly below what was shown").
 * The repository sends the cursor only when it is valid for the search (query + sort=recent).
 */
@RaftCoreInternalApi data class SearchPageStart(val offset: Int, val cursor: String? = null)

@RaftCoreInternalApi typealias SearchPageFetcher = suspend (page: SearchPageStart, limit: Int) -> DataResult<SearchSnapshot>

private fun searchPageAfter(loadedRows: Int, nextOffset: Int?, nextCursor: String?): SearchPageStart =
    SearchPageStart(offset = nextOffset ?: loadedRows, cursor = nextCursor)

@RaftCoreInternalApi fun SharedHomeSearchPanelState.nextSearchPage(): SearchPageStart =
    searchPageAfter(items.size, nextOffset, nextCursor)

private fun List<SearchScope>.toggleSearchScope(scope: SearchScope): List<SearchScope> =
    if (scope in this) filterNot { it == scope } else SearchScope.entries.filter { it == scope || it in this }

private fun List<SearchScope>.exclusiveSenderKind(): MemberKind? =
    when (exclusiveSenderTypeWireValue()) {
        "user" -> MemberKind.Human
        "agent" -> MemberKind.Agent
        else -> null
    }

@RaftCoreInternalApi fun List<SearchScope>.withSenderKindConflictResolved(kind: MemberKind): List<SearchScope> {
    val exclusiveKind = exclusiveSenderKind() ?: return this
    if (exclusiveKind == kind) return this
    return filterNot {
        (it == SearchScope.Humans && kind == MemberKind.Agent) ||
            (it == SearchScope.Agents && kind == MemberKind.Human)
    }
}

sealed interface SharedHomeSearchSavedIntent {
    data object ClearSavedSummary : SharedHomeSearchSavedIntent
    data object OpenSearch : SharedHomeSearchSavedIntent
    data object OpenSaved : SharedHomeSearchSavedIntent
    data object RefreshSaved : SharedHomeSearchSavedIntent
    data object PullRefreshSaved : SharedHomeSearchSavedIntent
    data class ObserveSavedFreshness(
        val token: Any,
        val serverId: String?,
        val visible: Boolean,
    ) : SharedHomeSearchSavedIntent
    data class StopObservingSavedFreshness(val token: Any) : SharedHomeSearchSavedIntent
    data object LoadMoreSaved : SharedHomeSearchSavedIntent
    data class Unsave(val item: InboxItem) : SharedHomeSearchSavedIntent
    data class SearchQueryChanged(val query: String) : SharedHomeSearchSavedIntent
    data object SubmitSearch : SharedHomeSearchSavedIntent
    data object RefreshSearch : SharedHomeSearchSavedIntent
    data object LoadMoreSearch : SharedHomeSearchSavedIntent
    data class PreselectSearchChannel(val channelId: String?) : SharedHomeSearchSavedIntent
    /** Filters by one sender, replacing any other; null clears it. */
    data class SetSearchSender(val senderId: String?) : SharedHomeSearchSavedIntent
    data class SetSearchChannel(val channelId: String?) : SharedHomeSearchSavedIntent
    data class SetSearchSort(val sort: SearchSort) : SharedHomeSearchSavedIntent
    data class SetSearchTimeRange(val range: SearchTimeRange) : SharedHomeSearchSavedIntent
    data class ToggleSearchScope(val scope: SearchScope) : SharedHomeSearchSavedIntent
    data object ClearSearchScopes : SharedHomeSearchSavedIntent
    data class SetMyMessagesOnly(val enabled: Boolean) : SharedHomeSearchSavedIntent
    data object ClearSearchFilters : SharedHomeSearchSavedIntent
    data class RecordSuccessfulSearchOpen(
        val query: String,
        val entityKind: SearchPersonalizationEntityKind? = null,
        val entityId: String? = null,
        // The server the opened row belongs to. A row from another server (a candidate snapshot
        // left over from before a switch) must not enter this server's history/frequent usage.
        val serverId: String? = null,
    ) : SharedHomeSearchSavedIntent
    data class RemoveSearchHistoryEntry(val query: String) : SharedHomeSearchSavedIntent
    data object ClearSearchHistory : SharedHomeSearchSavedIntent
}

private const val SavedInboxItemKeyPrefix = "saved:"

fun InboxItem.savedMessageIdOrNull(): MessageId? =
    key
        .takeIf { it.startsWith(SavedInboxItemKeyPrefix) }
        ?.removePrefix(SavedInboxItemKeyPrefix)
        ?.takeIf { it.isNotBlank() }
        ?.let(::MessageId)
        ?: when (kind) {
            InboxItemKind.Thread -> explicitFocusMessageId ?: latestActivityMessageId
            else -> resolveInboxAnchorMessageId()
        }

enum class SearchTimeRange(val key: String, val label: String) {
    Any("any", "ANY TIME"),
    Today("today", "TODAY"),
    Last7Days("7d", "LAST 7 DAYS"),
    Last30Days("30d", "LAST 30 DAYS")
}

data class SearchIsoBounds(
    val afterIso: String? = null,
    val beforeIso: String? = null
)

data class SearchSenderFilterItem(
    val id: String,
    val label: String,
    val handle: String,
    val kind: MemberKind,
    val sourceServerId: ServerId,
    val isSelf: Boolean = false,
    val avatarWireValue: String? = null,
    val description: String? = null
)

@RaftCoreInternalApi fun List<MemberProfile>.toSearchSenderFilters(
    currentUserId: String,
    sourceServerId: ServerId,
): List<SearchSenderFilterItem> =
    mapNotNull { member ->
        val memberId = member.id.value.trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
        if (member.serverId != null && member.serverId != sourceServerId) return@mapNotNull null
        SearchSenderFilterItem(
            id = memberId,
            label = member.displayName.ifBlank { member.handle.ifBlank { memberId } },
            handle = member.handle,
            kind = member.kind,
            sourceServerId = sourceServerId,
            isSelf = memberId == currentUserId,
            avatarWireValue = member.avatarWireValueForAvatarSlot(),
            description = member.description
        )
    }
        .distinctBy { "${it.kind}:${it.id}" }
        .sortedWith(
            compareByDescending<SearchSenderFilterItem> { it.isSelf }
                .thenBy { if (it.kind == MemberKind.Human) 0 else 1 }
                .thenBy { it.label.lowercase() }
        )

/**
 * Loads search results from offset 0 until at least [depth] rows are loaded (at least one page),
 * the server has no more, or a page fails. Pages are [pageSize] rows (the server caps a page at
 * 50), so a depth beyond one page takes several requests. The combined snapshot continues paging
 * where the last loaded page ended (its walk cursor, else its offset). A failure on the first page is returned as is; a failure on a
 * later page keeps the rows loaded so far and leaves more to load from there.
 */
@RaftCoreInternalApi suspend fun loadSearchSnapshotToDepth(
    depth: Int,
    pageSize: Int,
    fetchPage: SearchPageFetcher,
): DataResult<SearchSnapshot> {
    val first = fetchPage(SearchPageStart(offset = 0), pageSize)
    var combined = (first as? DataResult.Content)?.data ?: return first
    while (combined.hasMore && combined.items.size < depth) {
        val start = searchPageAfter(combined.items.size, combined.nextOffset, combined.nextCursor)
        when (val page = fetchPage(start, pageSize)) {
            is DataResult.Content -> {
                val items = (combined.items + page.data.items).distinctBy { it.key }
                val grew = items.size > combined.items.size
                combined =
                    combined.copy(
                        items = items,
                        totalCount = items.size,
                        hasMore = page.data.hasMore,
                        nextOffset = page.data.nextOffset,
                        nextCursor = page.data.nextCursor,
                        tooBroad = page.data.tooBroad,
                        relevanceFallback = page.data.relevanceFallback,
                        incomplete = page.data.incomplete,
                        searchedThrough = page.data.searchedThrough,
                        mayLackMessages = combined.mayLackMessages || page.data.mayLackMessages,
                    )
                // A page of rows already shown cannot make progress; stop instead of looping.
                if (!grew) break
            }
            is DataResult.Empty -> {
                combined = combined.copy(hasMore = false, nextOffset = null, nextCursor = null, incomplete = false, searchedThrough = null)
            }
            else -> break
        }
    }
    return DataResult.Content(combined)
}
