package build.raft.app.data

import build.raft.app.SharedThreadFreshnessLedger
import build.raft.app.FakeChannelRepository
import build.raft.app.toConversationSummary
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationSummary
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageConversationContext
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageUpdated
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.SyncResumeResponse
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.ThreadId
import build.raft.app.model.ThreadUpdated
import build.raft.app.data.realtime.PerReceiverStateVersionStore
import build.raft.app.network.sync.ReadStateV1Fact
import build.raft.app.network.sync.ReadStateV1ProductionCanary
import build.raft.app.network.sync.ReadStateV1ProductionOwner
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Shared SharedActivityStore test fixtures (moved out of SharedActivityStoreTest so
// facet suites such as SharedActivityStoreDoneOverlayTest reuse them).

/**
 * The store clock for a test scope: the virtual time of the TestCoroutineScheduler
 * in [scope]'s context (`runTest`'s `this` or `backgroundScope`). Never real
 * monotonic time. Legacy real-dispatcher (`runBlocking`) suites carry no scheduler
 * and get a clock frozen at 0, so holds never lapse and throttle windows never
 * elapse there; any case that asserts on time must run under `runTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun activityTestClock(scope: CoroutineScope): () -> Long {
    val scheduler = scope.coroutineContext[TestCoroutineScheduler] ?: return { 0L }
    return { scheduler.currentTime }
}

internal fun activityStore(
    scope: CoroutineScope,
    inboxRepository: InboxRepository = FakeInboxRepository(initialSnapshots = listOf(snapshot(emptyList()))),
    readReceiptRepository: ReadReceiptRepository = FakeReadReceiptRepository(),
    conversationRepository: ConversationRepository = FakeConversationRepository(),
    memberRepository: MemberRepository? = null,
    serverMembersStore: SharedServerMembersStore? = null,
    channelRepository: ChannelRepository? = null,
    persistSlices: List<MviPersistSlice<SharedActivityState, SharedActivityIntent>> = emptyList(),
    filterPreferences: ActivityFilterPreferenceRepository? = null,
    activityObjectsRepository: ActivityObjectsRepository? = null,
    tasksDataStore: SharedTasksDataStore? = null,
    perReceiverStateVersionStore: PerReceiverStateVersionStore =
        PerReceiverStateVersionStore(InMemoryRaftKeyValueStore()),
    authStore: RaftAuthSessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
    prewarmReplyThread: suspend (ActivityReplyThreadPrewarmMarker) -> DataResult<Unit> = {
        DataResult.Empty(EmptyReason.NoMessages)
    },
    replyThreadFreshnessLedger: SharedThreadFreshnessLedger = SharedThreadFreshnessLedger(),
    foregroundLoadGate: SharedForegroundLoadGate = SharedForegroundLoadGate(),
    replyThreadContentCached: suspend (ActivityReplyThreadPrewarmMarker) -> Boolean = { false },
    prewarmRateLimitPause: PrewarmRateLimitPause = PrewarmRateLimitPause(activityTestClock(scope)),
    apiEnvironmentId: () -> String = { "" },
    tailPrewarmDepthCap: Int = 20,
    readReceiptOwnerFactory: ((String, String) -> ReadReceiptOwner)? = null,
    readStateV1Canary: ReadStateV1ProductionCanary? = null,
    onUnreadCountsChanged: () -> Unit = {},
    onThreadUnfollowProjection: (SharedHomeIntent.ProjectThreadUnfollow) -> Unit = {},
    onSummaryFact: (ActivityUnreadSummaryFact) -> Unit = {},
    onSummaryInvalidated: (ActivityUnreadSummaryInvalidation) -> Unit = {},
    onBadgeReleased: (serverId: String) -> Unit = {},
    realtimeBackgroundRefreshIntervalMillis: Long = 60_000L,
    hiddenRealtimeBackgroundRefreshIntervalMillis: Long? = null,
    nowMillis: () -> Long = activityTestClock(scope),
    nowEpochMillis: () -> Long = { 0L },
    localMutationHoldMillis: Long = ActivityLocalMutationHoldMillis,
    beforeRealtimeHighWaterFold: () -> Unit = {},
    onRealtimePatchOwnerEntered: () -> Unit = {},
    onReadReceiptPredictionOwnerEntered: () -> Unit = {},
    staleRecoveryDelayMillis: (attempt: Int, retryAfterMillis: Long?) -> Long =
        { attempt, retryAfter -> raftStaleRecoveryDelayMillis(attempt, retryAfter) },
    diagnosticsLogger: (String) -> Unit = {},
    appForeground: kotlinx.coroutines.flow.StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(true),
    inboxInPlaceEnabled: (serverId: String) -> Boolean = { false },
    conversationsReadOnSight: () -> Set<String>? = { null },
    readOnSightThrough: (String) -> Long? = { null },
    subscribeReadOnSightLeft: ((String) -> Unit) -> (() -> Unit) = { {} },
    inPlaceReconcileIntervalMillis: Long = ActivityInPlaceReconcileIntervalMillis,
    inPlaceCheckSink: (serverId: String, check: ActivityInPlaceCheck) -> Unit = { _, _ -> },
    listRowLoweredSink: (serverId: String, lowered: ActivityListRowLowered) -> Unit = { _, _ -> },
    activityDoneTraceSink: (serverId: String, event: ActivityDoneTraceEvent) -> Unit = { _, _ -> },
    jointRemoteReadSink: (serverId: String, event: ActivityJointRemoteRead) -> Unit = { _, _ -> },
    listRecoverySink: (serverId: String, event: ActivityListRecovery) -> Unit = { _, _ -> },
    listRecoverySampleRate: (serverId: String) -> Double = { 1.0 },
    listRecoverySampleDraw: () -> Double = { 0.0 },
    listRecoveryRoundId: () -> String = ::randomActivityClientRequestId,
    inboxRowPositionEnabled: (serverId: String) -> Boolean = { false },
    peopleActivityRowsEnabled: (serverId: String) -> Boolean = { false },
    activityReplyLineEnabled: (serverId: String) -> Boolean = { false },
    rowRereadDelayMillis: Long = ActivityRowRereadDelayMillis,
    selectedReadFollowupDelayMillis: Long = ActivitySelectedReadFollowupDelayMillis,
    onSyncPullHint: (serverId: String, reason: String) -> Unit = { _, _ -> },
    syncInboxRowsEnabled: (serverId: String) -> Boolean = { false },
    knownThreadContext: (
        serverId: String,
        threadChannelId: String,
        parentMessageId: String,
        parentChannelId: String?,
    ) -> ActivityUnlistedThreadContext = { _, _, _, _ -> ActivityUnlistedThreadContext() },
    isBackgroundProjectionDeferred: () -> Boolean = { false },
    awaitBackgroundProjectionWindow: suspend (kotlinx.coroutines.flow.StateFlow<Boolean>) -> Unit = {},
    unreadFlipSink: (serverId: String, event: ActivityUnreadStateFlipped) -> Unit = { _, _ -> },
    taskWaitingOnYouEnabled: (serverId: String) -> Boolean = { false },
    activityClientRequestIdGenerator: () -> String = ::randomActivityClientRequestId,
    socketDownForMillis: (serverId: String) -> Long? = { null },
    pendingReadAllPollDelayMillis: Long = 1_000L,
    pendingReadAllMaxPolls: Int = 45,
    readAllPostWriteCatchUpMillis: Long = localMutationHoldMillis,
    activityReadAllTraceSink: (serverId: String, event: ActivityReadAllSettledEvent) -> Unit = { _, _ -> },
    readAllLeftoverCheckMillis: Long = ActivityReadAllLeftoverCheckMillis,
    readAllLeftoverAfterHoldMillis: Long = ActivityReadAllLeftoverAfterHoldMillis,
    activityPinsStore: SharedActivityPinsStore? = null,
    channelEntityStore: SharedChannelEntityStore? = null,
    readAllPositionRegistry: ActivityReadAllPositionRegistry = ActivityReadAllPositionRegistry(nowMillis = nowMillis),
): SharedActivityStore =
    SharedActivityStore(
        authStore = authStore,
        inboxRepository = inboxRepository,
        readReceiptRepository = readReceiptRepository,
        conversationRepository = conversationRepository,
        memberRepository = memberRepository,
        serverMembersStore = serverMembersStore,
        channelRepository = channelRepository,
        tasksDataStore = tasksDataStore,
        perReceiverStateVersionStore = perReceiverStateVersionStore,
        persistSlices = persistSlices,
        filterPreferences = filterPreferences,
        activityObjectsRepository = activityObjectsRepository,
        prewarmReplyThread = prewarmReplyThread,
        replyThreadFreshnessLedger = replyThreadFreshnessLedger,
        foregroundLoadGate = foregroundLoadGate,
        replyThreadContentCached = replyThreadContentCached,
        prewarmRateLimitPause = prewarmRateLimitPause,
        apiEnvironmentId = apiEnvironmentId,
        tailPrewarmDepthCap = tailPrewarmDepthCap,
        readReceiptOwnerFactory = readReceiptOwnerFactory,
        readStateV1Canary = readStateV1Canary,
        onUnreadCountsChanged = onUnreadCountsChanged,
        onThreadUnfollowProjection = onThreadUnfollowProjection,
        onSummaryFact = onSummaryFact,
        onSummaryInvalidated = onSummaryInvalidated,
        onBadgeReleased = onBadgeReleased,
        scope = scope,
        realtimeBackgroundRefreshIntervalMillis = realtimeBackgroundRefreshIntervalMillis,
        hiddenRealtimeBackgroundRefreshIntervalMillis = hiddenRealtimeBackgroundRefreshIntervalMillis,
        nowMillis = nowMillis,
        nowEpochMillis = nowEpochMillis,
        localMutationHoldMillis = localMutationHoldMillis,
        beforeRealtimeHighWaterFold = beforeRealtimeHighWaterFold,
        onRealtimePatchOwnerEntered = onRealtimePatchOwnerEntered,
        onReadReceiptPredictionOwnerEntered = onReadReceiptPredictionOwnerEntered,
        staleRecoveryDelayMillis = staleRecoveryDelayMillis,
        appForeground = appForeground,
        diagnosticsLogger = diagnosticsLogger,
        inboxInPlaceEnabled = inboxInPlaceEnabled,
        conversationsReadOnSight = conversationsReadOnSight,
        readOnSightThrough = readOnSightThrough,
        subscribeReadOnSightLeft = subscribeReadOnSightLeft,
        inboxRowPositionEnabled = inboxRowPositionEnabled,
        peopleActivityRowsEnabled = peopleActivityRowsEnabled,
        activityReplyLineEnabled = activityReplyLineEnabled,
        rowRereadDelayMillis = rowRereadDelayMillis,
        selectedReadFollowupDelayMillis = selectedReadFollowupDelayMillis,
        inPlaceReconcileIntervalMillis = inPlaceReconcileIntervalMillis,
        inPlaceCheckSink = inPlaceCheckSink,
        listRowLoweredSink = listRowLoweredSink,
        activityDoneTraceSink = activityDoneTraceSink,
        jointRemoteReadSink = jointRemoteReadSink,
        listRecoverySink = listRecoverySink,
        listRecoverySampleRate = listRecoverySampleRate,
        listRecoverySampleDraw = listRecoverySampleDraw,
        listRecoveryRoundId = listRecoveryRoundId,
        onSyncPullHint = onSyncPullHint,
        syncInboxRowsEnabled = syncInboxRowsEnabled,
        knownThreadContext = knownThreadContext,
        isBackgroundProjectionDeferred = isBackgroundProjectionDeferred,
        awaitBackgroundProjectionWindow = awaitBackgroundProjectionWindow,
        unreadFlipSink = unreadFlipSink,
        taskWaitingOnYouEnabled = taskWaitingOnYouEnabled,
        activityClientRequestIdGenerator = activityClientRequestIdGenerator,
        socketDownForMillis = socketDownForMillis,
        pendingReadAllPollDelayMillis = pendingReadAllPollDelayMillis,
        pendingReadAllMaxPolls = pendingReadAllMaxPolls,
        readAllPostWriteCatchUpMillis = readAllPostWriteCatchUpMillis,
        activityReadAllTraceSink = activityReadAllTraceSink,
        readAllLeftoverCheckMillis = readAllLeftoverCheckMillis,
        readAllLeftoverAfterHoldMillis = readAllLeftoverAfterHoldMillis,
        activityPinsStore = activityPinsStore,
        channelEntityStore = channelEntityStore,
        readAllPositionRegistry = readAllPositionRegistry,
    )

internal class FakeInboxRepository(
    private val initialSnapshots: List<InboxSnapshot>,
    private val moreSnapshots: List<InboxSnapshot> = emptyList(),
    private val failDone: Boolean = false,
    /** Suspends `loadInitial` call number N (1-based) until it returns: a load still on the network. */
    private val beforeInitialLoad: suspend (callNumber: Int) -> Unit = {}
) : InboxRepository {
    var initialLoadCount = 0
    var moreLoadCount = 0
    val initialLoadServerIds = mutableListOf<ServerId>()
    val initialLoadLimits = mutableListOf<Int>()
    val loadMoreOffsets = mutableListOf<Int>()
    val doneChannelIds = mutableListOf<ChannelId>()
    val doneFrontiers = mutableListOf<InboxDoneFrontier>()

    override suspend fun loadInitial(
        serverId: ServerId,
        filter: InboxFilter,
        limit: Int
    ): DataResult<InboxSnapshot> {
        val snapshot =
            initialSnapshots.getOrElse(initialLoadCount++) { initialSnapshots.last() }
                .also {
                    initialLoadServerIds += serverId
                    initialLoadLimits += limit
                }
        beforeInitialLoad(initialLoadCount)
        return DataResult.Content(snapshot)
    }

    override suspend fun loadMore(
        serverId: ServerId,
        filter: InboxFilter,
        offset: Int,
        limit: Int
    ): DataResult<InboxSnapshot> {
        loadMoreOffsets += offset
        return DataResult.Content(moreSnapshots.getOrElse(moreLoadCount++) { moreSnapshots.last() })
    }

    override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier): DataResult<InboxDoneResult> {
        doneChannelIds += channelId
        doneFrontiers += frontier
        return if (failDone) {
            DataResult.Error(ScreenError("done_failed"))
        } else {
            DataResult.Content(InboxDoneResult(channelId))
        }
    }
}

internal class FakeReadReceiptRepository(
    private val pendingInboxReadAllResult: CompletableDeferred<DataResult<ReadReceiptResult>>? = null,
    /** `POST /channels/:id/unread`'s answer (default: a rewind that left one unread). */
    private val unreadResult: (ChannelId) -> ReadReceiptResult = { channelId ->
        ReadReceiptResult(channelId = channelId, unreadCount = 1)
    },
    private val onInboxReadAll: suspend (serverId: ServerId, clientRequestId: String?) -> Unit = { _, _ -> },
    private val inboxReadAllPosition: String? = null,
) : ReadReceiptRepository {
    val readAllChannelIds = mutableListOf<ChannelId>()
    val unreadChannelIds = mutableListOf<ChannelId>()
    val inboxReadAllServerIds = mutableListOf<ServerId>()
    val inboxReadAllRequestIds = mutableListOf<Pair<ServerId, String?>>()

    override suspend fun getUnreadCounts(serverId: ServerId): DataResult<ChannelUnreadSnapshot> =
        error("unused")

    override suspend fun markChannelReadToSeq(channelId: ChannelId, seq: Long): DataResult<ReadReceiptResult> =
        error("unused")

    override suspend fun markChannelReadAll(channelId: ChannelId): DataResult<ReadReceiptResult> {
        readAllChannelIds += channelId
        return DataResult.Content(ReadReceiptResult(channelId = channelId))
    }

    override suspend fun markChannelUnread(channelId: ChannelId): DataResult<ReadReceiptResult> {
        unreadChannelIds += channelId
        return DataResult.Content(unreadResult(channelId))
    }

    override suspend fun markInboxReadAll(serverId: ServerId): DataResult<ReadReceiptResult> =
        markInboxReadAll(serverId, clientRequestId = null)

    override suspend fun markInboxReadAll(
        serverId: ServerId,
        clientRequestId: String?,
    ): DataResult<ReadReceiptResult> {
        inboxReadAllServerIds += serverId
        inboxReadAllRequestIds += serverId to clientRequestId
        onInboxReadAll(serverId, clientRequestId)
        pendingInboxReadAllResult?.let { return it.await() }
        return DataResult.Content(ReadReceiptResult(readAllPosition = inboxReadAllPosition))
    }

    var frontierPollResponder: (suspend (ServerId, String, Long) -> Boolean?)? = null
    var frontierResultResponder: (suspend (ServerId, String, Long) -> ReadMutationFrontierResult?)? = null
    val frontierPollCalls = mutableListOf<Triple<ServerId, String, Long>>()

    override suspend fun checkReadMutationTerminal(
        serverId: ServerId,
        mutationId: String,
        authoritySeq: Long,
    ): Boolean? {
        frontierPollCalls += Triple(serverId, mutationId, authoritySeq)
        return frontierPollResponder?.invoke(serverId, mutationId, authoritySeq)
    }

    override suspend fun checkReadMutationFrontier(
        serverId: ServerId,
        mutationId: String,
        authoritySeq: Long,
    ): ReadMutationFrontierResult? {
        frontierResultResponder?.let { responder ->
            frontierPollCalls += Triple(serverId, mutationId, authoritySeq)
            return responder(serverId, mutationId, authoritySeq)
        }
        return checkReadMutationTerminal(serverId, mutationId, authoritySeq)?.let { terminal ->
            ReadMutationFrontierResult(terminal = terminal, readAllPosition = null)
        }
    }
}

internal class FakeConversationRepository : ConversationRepository {
    val doneThreadChannelIds = mutableListOf<ChannelId>()
    val doneThreadFrontiers = mutableListOf<InboxDoneFrontier>()
    val followedParentMessageIds = mutableListOf<MessageId>()
    val unfollowedThreadChannelIds = mutableListOf<ChannelId>()
    var followResult: DataResult<ThreadActionResult> =
        DataResult.Content(ThreadActionResult(ChannelId("thread-channel"), changed = true))
    var unfollowResult: DataResult<ThreadActionResult> =
        DataResult.Content(ThreadActionResult(ChannelId("thread-channel"), changed = true))
    /** When set, `unfollowThread` waits for it: an Unfollow still on the network. */
    var unfollowGate: CompletableDeferred<Unit>? = null

    /** `GET /channels/:id` calls (the access check) with their priority, and how each answers. */
    val detailRequests = mutableListOf<Pair<ChannelId, DataRequestPriority>>()
    var detailResponder: suspend (ChannelId) -> DataResult<ConversationSummary> =
        { DataResult.Empty(EmptyReason.NoMessages) }

    override suspend fun getConversationDetail(
        channelId: ChannelId,
        priority: DataRequestPriority
    ): DataResult<ConversationSummary> {
        detailRequests += channelId to priority
        return detailResponder(channelId)
    }

    override suspend fun getThread(threadId: ThreadId, includeFollowedSummaries: Boolean, limit: Int): DataResult<ThreadSnapshot> =
        error("unused")

    override suspend fun getReplyThread(parentChannelId: ChannelId, parentMessageId: MessageId, includeFollowedSummaries: Boolean, limit: Int): DataResult<ThreadSnapshot> =
        error("unused")

    override suspend fun getMessageContext(messageId: MessageId, channelId: ChannelId?): DataResult<ThreadSnapshot> =
        error("unused")

    override suspend fun loadOlderMessages(threadId: ThreadId, beforeSeq: Long, limit: Int): DataResult<ThreadSnapshot> =
        error("unused")

    override suspend fun loadNewerMessages(threadId: ThreadId, afterSeq: Long, limit: Int): DataResult<ThreadSnapshot> =
        error("unused")

    override suspend fun syncNewerMessages(threadId: ThreadId, sinceSeq: Long, limit: Int): DataResult<ThreadSnapshot> =
        error("unused")

    override suspend fun getChannelThreads(channelId: ChannelId, limit: Int): DataResult<ThreadListSnapshot> =
        error("unused")

    override suspend fun getFollowedThreads(serverId: ServerId, limit: Int): DataResult<ThreadListSnapshot> =
        error("unused")

    override suspend fun createOrOpenThread(channelId: ChannelId, parentMessageId: MessageId): DataResult<ThreadActionResult> =
        error("unused")

    override suspend fun followThread(parentMessageId: MessageId): DataResult<ThreadActionResult> {
        followedParentMessageIds += parentMessageId
        return followResult
    }

    val followedTaskConversationIds = mutableListOf<ChannelId>()

    override suspend fun followTaskConversation(conversationChannelId: ChannelId): DataResult<ThreadActionResult> {
        followedTaskConversationIds += conversationChannelId
        return followResult
    }

    override suspend fun unfollowThread(threadChannelId: ChannelId): DataResult<ThreadActionResult> {
        unfollowedThreadChannelIds += threadChannelId
        unfollowGate?.await()
        return unfollowResult
    }

    var markThreadDoneResult: DataResult<ThreadActionResult>? = null

    override suspend fun markThreadDone(threadChannelId: ChannelId, frontier: InboxDoneFrontier): DataResult<ThreadActionResult> {
        doneThreadChannelIds += threadChannelId
        doneThreadFrontiers += frontier
        return markThreadDoneResult ?: DataResult.Content(ThreadActionResult(threadChannelId = threadChannelId, changed = true))
    }

    override suspend fun markThreadUndone(threadChannelId: ChannelId): DataResult<ThreadActionResult> =
        error("unused")

    override suspend fun uploadAttachments(request: AttachmentUploadRequest): DataResult<AttachmentUploadResult> =
        error("unused")

    override suspend fun getAttachmentOpenTarget(attachmentId: AttachmentId): DataResult<AttachmentOpenTarget> =
        error("unused")

    override suspend fun getChannelFiles(channelId: ChannelId, limit: Int, cursor: String?): DataResult<ChannelFilesSnapshot> =
        error("unused")

    override suspend fun sendMessage(
        channelId: ChannelId,
        body: String,
        attachmentIds: List<AttachmentId>,
        asTask: Boolean,
        randomId: String?
    ): DataResult<SendMessageResult> =
        error("unused")
}

internal fun activityItem(
    channelId: String,
    unreadCount: Int = 0
): InboxItem =
    InboxItem(
        key = "channel:$channelId",
        kind = InboxItemKind.Channel,
        channelId = ChannelId(channelId),
        channelName = channelId,
        unreadCount = unreadCount,
        firstUnreadMessageId = if (unreadCount > 0) MessageId("first-$channelId") else null,
        lastMessageId = MessageId("last-$channelId"),
        latestActivityMessageId = MessageId("latest-$channelId")
    )

internal fun message(
    id: String,
    channelId: String = "channel-1",
    authorId: String = "user-2",
    body: String = "message $id",
    timestamp: String = "2026-07-13T03:00:00Z",
    seq: Long? = null,
    conversationContext: MessageConversationContext? = null
): Message =
    Message(
        id = MessageId(id),
        threadId = ThreadId(channelId),
        channelId = ChannelId(channelId),
        author =
            MemberProfile(
                id = MemberId(authorId),
                displayName = "User $authorId",
                handle = authorId,
                kind = MemberKind.Human
            ),
        timestampLabel = timestamp,
        body = body,
        seq = seq,
        conversationContext = conversationContext
    )

internal fun threadItem(
    channelId: String,
    threadChannelId: String? = channelId,
    unreadCount: Int = 0
): InboxItem =
    InboxItem(
        key = "thread:$channelId",
        kind = InboxItemKind.Thread,
        channelId = ChannelId(channelId),
        channelName = "general",
        threadChannelId = threadChannelId?.let(::ChannelId),
        parentChannelId = ChannelId("parent-channel"),
        parentMessageId = MessageId("parent-message"),
        unreadCount = unreadCount,
        firstUnreadMessageId = if (unreadCount > 0) MessageId("first-$channelId") else null,
        latestActivityMessageId = MessageId("latest-thread")
    )

internal fun mentionActionItem(resolutionId: String): InboxItem =
    InboxItem(
        key = "mention_action:$resolutionId",
        kind = InboxItemKind.MentionAction,
        channelId = ChannelId("channel-1"),
        channelName = "android-dev",
        channelKind = ConversationKind.Channel,
        lastMessageId = MessageId("message-1"),
        lastMessagePreview = "Can someone ping @missing-human?",
        lastMessageAt = "2026-06-26T02:40:00Z",
        mentionActionId = resolutionId,
        pendingMentionActions =
            listOf(
                PendingMentionAction(
                    resolutionId = resolutionId,
                    messageId = MessageId("message-1"),
                    channelId = ChannelId("channel-1"),
                    channelName = "android-dev",
                    targetType = "user",
                    targetHandle = "missing-human",
                    availableActions = listOf("notify", "invite")
                )
            )
    )

internal fun snapshot(
    items: List<InboxItem>,
    serverId: String = "server-1",
    hasMore: Boolean = false,
    nextOffset: Int? = null,
    totalCount: Int = items.size,
    totalUnreadCount: Int = items.sumOf { it.unreadCount }
): InboxSnapshot =
    InboxSnapshot(
        server = ServerSummary(id = ServerId(serverId), name = "Slock"),
        items = items,
        totalCount = totalCount,
        totalUnreadCount = totalUnreadCount,
        hasMore = hasMore,
        nextOffset = nextOffset
    )

internal fun sampleSession(
    userId: String = "user-1",
    serverId: String = "server-1"
): StoredAuthSession =
    StoredAuthSession(
        user = StoredAuthUser(id = userId, email = "$userId@slock.local", displayName = "User One"),
        accessToken = "access",
        refreshToken = "refresh",
        selectedServerId = serverId,
        servers = listOf(StoredAuthServer(id = serverId, name = "Slock"))
    )

internal class InMemoryPersistStorage : MviPersistStorage {
    private val values = mutableMapOf<String, String>()

    override fun read(key: String): String? = values[key]

    override fun write(key: String, value: String) {
        values[key] = value
    }

    override fun remove(key: String) {
        values.remove(key)
    }
}

/** The same inbox body served from the server's remembered copy (slock `routes/rwStaleRead.ts`). */
internal fun rwStaleInboxResponse(
    response: HomeNetworkResponse,
    reason: String = "rw_overloaded",
    ageSeconds: Long? = null,
): HomeNetworkResponse =
    response.copy(
        responseHeaders =
            buildMap {
                put("X-Raft-Stale", listOf(reason))
                if (ageSeconds != null) {
                    put("X-Raft-Stale-Age", listOf(ageSeconds.toString()))
                }
            }
    )

/** A fresh `200` `GET channels/inbox` first page of channel rows ([channelId] to unread count). */
internal fun freshInboxResponse(vararg rows: Pair<String, Int>): HomeNetworkResponse =
    HomeNetworkResponse(
        200,
        """{"items":[${rows.joinToString(",") { (id, unread) -> inboxChannelRowJson(id, unread) }}],""" +
            """"hasMore":false,"totalCount":${rows.size},"totalUnreadCount":${rows.sumOf { it.second }}}"""
    )

private fun inboxChannelRowJson(channelId: String, unreadCount: Int): String =
    """
    {"kind":"channel","channelId":"$channelId","channelName":"$channelId","channelType":"channel",
     "lastMessageId":"m-$channelId","latestActivitySeq":"41","doneFrontierSeq":"41","firstUnreadMessageId":null,
     "firstMentionMessageId":null,"lastMessageAt":"2026-10-24T09:50:00Z","lastMessagePreview":"hi",
     "lastMessageSenderType":"user","lastMessageSenderId":"u-2","lastMessageSenderName":"U",
     "unreadCount":$unreadCount,"hasMention":false}
    """.trimIndent()

/** slock `routes/errorResponse.ts`: `503` + `Retry-After: 2` + code `rw_overloaded`. */
internal fun rwOverloadedInboxResponse(): HomeNetworkResponse =
    HomeNetworkResponse(
        code = 503,
        bodyText = null,
        errorBodyText = """{"error":"Temporarily overloaded, retry shortly","code":"rw_overloaded","retryable":true}""",
        responseHeaders = mapOf("Retry-After" to listOf("2"))
    )

/**
 * `GET channels/inbox` answered from [responses] in order (the last one repeats), for the real
 * [RealInboxRepository] under virtual time; [requestTimes] records each request's virtual time.
 */
internal class ScriptedInboxNetwork(
    private val testScope: TestScope,
    private val responses: List<HomeNetworkResponse>,
    private val gate: CompletableDeferred<Unit>? = null
) : RaftNetworkClient {
    val requestTimes = mutableListOf<Long>()

    override suspend fun request(
        priority: DataRequestPriority,
        path: String,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        bodyText: String?
    ): HomeNetworkResponse {
        if (path == "channels/inbox/done" && method == "POST") {
            return HomeNetworkResponse(200, """{"ok":true}""")
        }
        check(path == "channels/inbox" && method == "GET") { "unexpected $method $path" }
        requestTimes += testScope.testScheduler.currentTime
        gate?.await()
        return responses.getOrElse(requestTimes.size - 1) { responses.last() }
    }
}
