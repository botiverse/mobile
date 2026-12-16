package build.raft.app.contract

import build.raft.app.data.ActivityDoneHoldKind
import build.raft.app.data.ActivityRemoteDoneOutcome
import build.raft.app.data.ComputerSummary
import build.raft.app.data.ConversationRepository
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.FakeConversationRepository
import build.raft.app.data.FakeInboxRepository
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.InboxDoneFrontier
import build.raft.app.data.InboxDoneResult
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxRepository
import build.raft.app.model.InboxItemKind
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RaftSyncChannelMembersRefreshResult
import build.raft.app.data.RaftSyncChangesStoreRouter
import build.raft.app.data.RaftSyncScope
import build.raft.app.data.RaftSyncSnapshotRead
import build.raft.app.data.RaftSyncStoreTargets
import build.raft.app.data.RealConversationRepository
import build.raft.app.data.RealInboxRepository
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedActivityIntent
import build.raft.app.data.SharedActivityStore
import build.raft.app.data.ThreadActionResult
import build.raft.app.data.activityItem
import build.raft.app.data.activityStore
import build.raft.app.data.message
import build.raft.app.data.parseSyncChangesPage
import build.raft.app.data.sampleSession
import build.raft.app.data.snapshot
import build.raft.app.data.syncChangesBody
import build.raft.app.data.syncStaleWithState
import build.raft.app.data.threadItem
import build.raft.app.data.toSyncApplyPlan
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageConversationContext
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageSystemProvenance
import build.raft.app.model.MessageType
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** App-side gaps beside each case's own `knownGaps` (empty: every agreed Activity Done case holds). */
internal val AppActivityDoneKnownGaps: Map<String, String> = emptyMap()

/** One way the app can run an Activity Done case: [decline] says why it cannot (null = it can). */
internal class ActivityDoneCaseDriver(
    val name: String,
    val decline: (ActivityDoneContractCase) -> String?,
    val run: suspend TestScope.(ActivityDoneContractCase) -> List<String>,
)

internal sealed interface ActivityDoneCasePlan {
    data class Run(val driver: ActivityDoneCaseDriver) : ActivityDoneCasePlan

    data class Skip(val reason: String, val driver: ActivityDoneCaseDriver? = null) : ActivityDoneCasePlan

    data class Misconfigured(val reason: String) : ActivityDoneCasePlan
}

internal val ActivityDoneCaseDrivers: List<ActivityDoneCaseDriver> =
    listOf(doneRequestDriver(), remoteDoneDriver(), doneFrontierHoldDriver())

internal fun planActivityDoneCase(case: ActivityDoneContractCase): ActivityDoneCasePlan {
    if (case.status == "pending-product-decision") {
        return ActivityDoneCasePlan.Skip(
            "pending product decision: ${case.decision?.question} (owner ${case.decision?.owner})"
        )
    }
    if (case.status != "agreed") return ActivityDoneCasePlan.Skip("status '${case.status}' is not one this loader knows")
    val misses = mutableListOf<String>()
    val driver =
        ActivityDoneCaseDrivers.firstOrNull { candidate ->
            val reason = candidate.decline(case)
            if (reason != null) misses += "${candidate.name}: $reason"
            reason == null
        }
    case.knownGaps.firstOrNull { it.client == "app" }?.let { gap ->
        return ActivityDoneCasePlan.Skip("app gap: ${gap.reason}", driver)
    }
    AppActivityDoneKnownGaps[case.id]?.let { reason -> return ActivityDoneCasePlan.Skip("app gap: $reason", driver) }
    return if (driver != null) {
        ActivityDoneCasePlan.Run(driver)
    } else {
        ActivityDoneCasePlan.Misconfigured("${case.id}: no app driver (${misses.joinToString("; ")})")
    }
}

private const val DoneViewerId = "viewer-1"
private const val DoneServerId = "server-1"
private const val RemoteDoneConversationId = "channel-1"

// ---- done_request --------------------------------------------------------------------------------

private fun doneRequestDriver() =
    ActivityDoneCaseDriver(
        name = "done_request",
        decline = { case ->
            when {
                case.rule != "done_request" -> "not a done_request case"
                case.given.row?.id == null -> "no given.row with id"
                case.steps.isNotEmpty() -> "done_request has no steps"
                case.expect?.requestPresent != true -> "no expected request"
                else -> null
            }
        },
        run = { case -> runDoneRequestCase(case) },
    )

private data class RecordedDonePost(val method: String, val path: String, val body: JsonObject)

private class DoneRequestRecordingNetworkClient(private val inboxBody: String) : RaftNetworkClient {
    val posts = mutableListOf<RecordedDonePost>()

    override suspend fun request(
        priority: DataRequestPriority,
        path: String,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        bodyText: String?,
    ): HomeNetworkResponse {
        val cleanPath = path.trim('/')
        if (method == "GET" && cleanPath == "channels/inbox") {
            return HomeNetworkResponse(code = 200, bodyText = inboxBody)
        }
        val body = Json.parseToJsonElement(bodyText.orEmpty()).jsonObject
        posts += RecordedDonePost(method = method, path = "/api/$cleanPath", body = body)
        return HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
    }
}

private fun ActivityDoneGivenRow.toWireInboxBody(): String {
    val rowId = id!!
    val frontierEntry =
        if (doneFrontierSeqPresent) {
            "doneFrontierSeq" to (doneFrontierSeq?.let(::JsonPrimitive) ?: JsonNull)
        } else {
            null
        }
    val itemObj =
        when (kind) {
            ActivityDoneRowKind.Channel,
            ActivityDoneRowKind.Dm -> {
                val isDm = kind == ActivityDoneRowKind.Dm
                JsonObject(
                    buildMap {
                        put("kind", JsonPrimitive(if (isDm) "dm" else "channel"))
                        put("channelId", JsonPrimitive(rowId))
                        put("channelName", JsonPrimitive(rowId))
                        put("channelType", JsonPrimitive(if (isDm) "dm" else "channel"))
                        put("lastMessageId", JsonPrimitive("m-$rowId"))
                        put("latestActivitySeq", JsonPrimitive("100"))
                        frontierEntry?.let { put(it.first, it.second) }
                        put("lastMessageAt", JsonPrimitive("2026-11-01T00:00:00.000Z"))
                        put("lastMessagePreview", JsonPrimitive("hi"))
                        put("lastMessageSenderType", JsonPrimitive("user"))
                        put("lastMessageSenderId", JsonPrimitive("user-2"))
                        put("lastMessageSenderName", JsonPrimitive("peer"))
                        put("unreadCount", JsonPrimitive(1))
                        put("hasMention", JsonPrimitive(false))
                    }
                )
            }
            ActivityDoneRowKind.Thread ->
                JsonObject(
                    buildMap {
                        put("kind", JsonPrimitive("thread"))
                        put("threadChannelId", JsonPrimitive(rowId))
                        put("parentMessageId", JsonPrimitive("parent-$rowId"))
                        put("parentChannelId", JsonPrimitive("parent-channel"))
                        put("parentChannelName", JsonPrimitive("general"))
                        put("parentChannelType", JsonPrimitive("channel"))
                        put("parentMessagePreview", JsonPrimitive("hi"))
                        put("parentMessageSenderType", JsonPrimitive("user"))
                        put("parentMessageSenderId", JsonPrimitive("user-2"))
                        put("latestActivitySeq", JsonPrimitive("100"))
                        frontierEntry?.let { put(it.first, it.second) }
                        put("replyCount", JsonPrimitive(1))
                        put("lastReplyAt", JsonPrimitive("2026-11-01T00:00:00.000Z"))
                        put("unreadCount", JsonPrimitive(1))
                        put("latestActivityPreview", JsonPrimitive("reply"))
                        put("latestActivitySenderType", JsonPrimitive("user"))
                        put("latestActivitySenderId", JsonPrimitive("user-2"))
                        put("latestActivityMessageId", JsonPrimitive("reply-$rowId"))
                        put("lastActivityAt", JsonPrimitive("2026-11-01T00:00:00.000Z"))
                        put("hasMention", JsonPrimitive(false))
                    }
                )
        }
    return JsonObject(
        mapOf(
            "items" to JsonArray(listOf(itemObj)),
            "hasMore" to JsonPrimitive(false),
            "totalCount" to JsonPrimitive(1),
            "totalUnreadCount" to JsonPrimitive(1),
            "activeUnreadCount" to JsonPrimitive(1),
        )
    ).toString()
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun TestScope.runDoneRequestCase(case: ActivityDoneContractCase): List<String> {
    val auth = InMemoryRaftAuthSessionStore(sampleSession(userId = DoneViewerId, serverId = DoneServerId))
    val network = DoneRequestRecordingNetworkClient(case.given.row!!.toWireInboxBody())
    val inbox = RealInboxRepository(auth, network, parseDispatcher = UnconfinedTestDispatcher(testScheduler))
    val conversations = RealConversationRepository(auth, network)
    val store =
        activityStore(
            scope = backgroundScope,
            inboxRepository = inbox,
            conversationRepository = conversations,
            authStore = auth,
            nowMillis = { testScheduler.currentTime },
        )
    store.dispatch(SharedActivityIntent.LoadInitial)
    runCurrent()
    val loaded = store.state.value.items.singleOrNull() ?: return listOf("the harness did not load the given row")

    store.dispatch(SharedActivityIntent.MarkDone(loaded))
    runCurrent()

    val expected = case.expect!!.request
    if (expected == null) {
        return if (network.posts.isEmpty()) {
            emptyList()
        } else {
            listOf("expected no Done request, got ${network.posts}")
        }
    }
    if (network.posts.size != 1) {
        return listOf("expected 1 Done request ($expected), got ${network.posts.size}: ${network.posts}")
    }
    val actual = network.posts.single()
    val failures = mutableListOf<String>()
    if (actual.method != expected.method) failures += "method: expected ${expected.method}, got ${actual.method}"
    if (actual.path != expected.path) failures += "path: expected ${expected.path}, got ${actual.path}"
    if (actual.body != expected.body) failures += "body: expected ${expected.body}, got ${actual.body}"
    return failures
}

// ---- remote_done ---------------------------------------------------------------------------------

private fun remoteDoneDriver() =
    ActivityDoneCaseDriver(
        name = "remote_done",
        decline = { case ->
            when {
                case.rule != "remote_done" -> "not a remote_done case"
                case.given.rows == null -> "no given.rows"
                case.steps.size != 1 || case.steps.single() !is ActivityDoneStep.SyncConversation ->
                    "remote_done expects one syncConversation step"
                case.expect?.outcome == null -> "no expected outcome"
                else -> null
            }
        },
        run = { case -> runRemoteDoneCase(case) },
    )

private fun ActivityDoneRemoteRow.toHeldItem(): InboxItem =
    when (kind) {
        ActivityDoneRowKind.Channel ->
            activityItem(RemoteDoneConversationId, unreadCount = 1).copy(
                channelKind = if (joint) ConversationKind.Joint else ConversationKind.Channel,
                channelType = if (joint) "joint" else "channel",
                latestActivitySeq = latestActivitySeq,
                readStateLatestActivitySeq = latestActivitySeq,
            )
        ActivityDoneRowKind.Dm ->
            activityItem(RemoteDoneConversationId, unreadCount = 1).copy(
                key = "dm:$RemoteDoneConversationId",
                kind = InboxItemKind.DirectMessage,
                channelKind = if (joint) ConversationKind.Joint else ConversationKind.DirectMessage,
                channelType = if (joint) "joint" else "dm",
                latestActivitySeq = latestActivitySeq,
                readStateLatestActivitySeq = latestActivitySeq,
            )
        ActivityDoneRowKind.Thread ->
            threadItem(RemoteDoneConversationId, unreadCount = 1).copy(
                parentChannelKind = if (joint) ConversationKind.Joint else ConversationKind.Channel,
                parentChannelType = if (joint) "joint" else "channel",
                latestActivitySeq = latestActivitySeq,
                readStateLatestActivitySeq = latestActivitySeq,
            )
    }

private fun ActivityDoneStep.SyncConversation.toSyncChangesJson(): String {
    val doneJson =
        done?.let { d ->
            JsonObject(
                mapOf(
                    "done" to JsonPrimitive(d.done),
                    "doneFrontierSeq" to (d.doneFrontierSeq?.let(::JsonPrimitive) ?: JsonNull),
                )
            ).toString()
        }
    val followJson =
        follow?.let { f ->
            JsonObject(
                mapOf(
                    "followed" to JsonPrimitive(f.followed),
                    "threadDone" to JsonPrimitive(f.threadDone),
                )
            ).toString()
        }
    val change =
        syncStaleWithState(
            seq = 1L,
            conversationId = RemoteDoneConversationId,
            done = doneJson,
            follow = followJson,
        )
    return syncChangesBody(cursor = "c1.1.1", changes = listOf(change))
}

private class RemoteDoneSyncTargets(private val store: SharedActivityStore) : RaftSyncStoreTargets {
    var homeRefreshed = false
    var activityRefreshed = false

    override fun rosterServer(serverId: String): ServerSummary? = null

    override suspend fun supersedeRosterLoad(serverId: String, reason: String) = Unit

    override fun machineNames(serverId: String): Map<String, String> = emptyMap()

    override suspend fun applyRosterRows(
        serverId: String,
        upserts: List<MemberProfile>,
        deletes: List<Pair<MemberId, MemberKind>>,
    ) = Unit

    override suspend fun applyMachineRows(serverId: String, upserts: List<ComputerSummary>, deletes: Set<String>) = Unit

    override fun refreshHome(serverId: String, reason: String) {
        homeRefreshed = true
    }

    override fun refreshActivity(serverId: String, reason: String) {
        activityRefreshed = true
    }

    override suspend fun applyRemoteDone(serverId: String, channelId: String, doneFrontierSeq: String?): ActivityRemoteDoneOutcome =
        store.applyRemoteDone(channelId, doneFrontierSeq)

    override suspend fun refreshChannelMembers(
        serverId: String,
        channelIds: Set<String>?,
        reason: String,
    ): RaftSyncChannelMembersRefreshResult = RaftSyncChannelMembersRefreshResult.AllSucceeded

    override suspend fun reloadRoster(serverId: String, reason: String): RaftSyncSnapshotRead = RaftSyncSnapshotRead.Taken

    override suspend fun reloadMachines(serverId: String, reason: String): RaftSyncSnapshotRead = RaftSyncSnapshotRead.Taken

    override suspend fun applyMessageRows(serverId: String, messages: List<Message>) = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun TestScope.runRemoteDoneCase(case: ActivityDoneContractCase): List<String> {
    val rows = case.given.rows!!.map(ActivityDoneRemoteRow::toHeldItem)
    // Two identical snapshots: initial load + lagging refresh (checks the Done hold when removed).
    val inbox = FakeInboxRepository(initialSnapshots = listOf(snapshot(rows, serverId = DoneServerId), snapshot(rows, serverId = DoneServerId)))
    val store =
        activityStore(
            scope = backgroundScope,
            inboxRepository = inbox,
            authStore = InMemoryRaftAuthSessionStore(sampleSession(userId = DoneViewerId, serverId = DoneServerId)),
            nowMillis = { testScheduler.currentTime },
        )
    store.dispatch(SharedActivityIntent.LoadInitial)
    runCurrent()
    val initialItems = store.state.value.items

    val step = case.steps.single() as ActivityDoneStep.SyncConversation
    val page = parseSyncChangesPage(step.toSyncChangesJson()) ?: return listOf("failed to parse syncConversation change")
    val targets = RemoteDoneSyncTargets(store)
    val router = RaftSyncChangesStoreRouter(targets)
    router.apply(RaftSyncScope("production", DoneViewerId, DoneServerId), page.changes.toSyncApplyPlan())
    runCurrent()

    val afterItems = store.state.value.items
    val listReadRequested = targets.activityRefreshed || targets.homeRefreshed
    val actualOutcome =
        when {
            listReadRequested -> "cannotTell"
            rows.isNotEmpty() && afterItems.isEmpty() -> "removed"
            afterItems == initialItems -> "keptNewerActivity"
            else -> return listOf("unexpected state: listRead=$listReadRequested items=$afterItems (initial=$initialItems)")
        }
    val expected = case.expect!!.outcome!!
    val failures = mutableListOf<String>()
    if (actualOutcome != expected) {
        failures += "outcome: expected $expected, got $actualOutcome"
    }
    if ((expected == "cannotTell" || expected == "keptNewerActivity") && afterItems != initialItems) {
        failures += "$expected must leave the rows unchanged (expected $initialItems, got $afterItems)"
    }
    if (expected == "removed" && actualOutcome == "removed") {
        // README: "removed, with the same Done hold as a local Done".
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        if (store.state.value.items.isNotEmpty()) {
            failures += "removed row reappeared on a lagging refresh (Done hold missing): ${store.state.value.items}"
        }
    }
    return failures
}

// ---- done_frontier_hold --------------------------------------------------------------------------

private fun doneFrontierHoldDriver() =
    ActivityDoneCaseDriver(
        name = "done_frontier_hold",
        decline = { case ->
            when {
                case.rule != "done_frontier_hold" -> "not a done_frontier_hold case"
                case.given.row?.latestMessageId == null -> "no given.row with latestMessageId"
                case.steps.isEmpty() -> "done_frontier_hold needs steps"
                case.expect == null -> "no expect"
                case.checkpoints.any { it.afterStep !in 1..case.steps.size } -> "a checkpoint is out of range"
                else -> null
            }
        },
        run = { case -> runDoneFrontierHoldCase(case) },
    )

private class GatedHoldInbox(private val first: InboxSnapshot) : InboxRepository by FakeInboxRepository(listOf(first)) {
    var loadCount = 0
    var pendingLoad: CompletableDeferred<InboxSnapshot>? = null
        private set
    var pendingDone: CompletableDeferred<DataResult<InboxDoneResult>>? = null
        private set

    override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
        loadCount += 1
        if (loadCount == 1) return DataResult.Content(first)
        val deferred = CompletableDeferred<InboxSnapshot>()
        pendingLoad = deferred
        try {
            return DataResult.Content(deferred.await())
        } finally {
            if (pendingLoad === deferred) pendingLoad = null
        }
    }

    // `by` hands every member to the delegate, defaults too: the store's serverId overload must come here.
    override suspend fun markDone(
        serverId: ServerId?,
        channelId: ChannelId,
        frontier: InboxDoneFrontier,
    ): DataResult<InboxDoneResult> = markDone(channelId, frontier)

    override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier): DataResult<InboxDoneResult> {
        val deferred = CompletableDeferred<DataResult<InboxDoneResult>>()
        pendingDone = deferred
        try {
            return deferred.await()
        } finally {
            if (pendingDone === deferred) pendingDone = null
        }
    }
}

private class GatedHoldConversations : ConversationRepository by FakeConversationRepository() {
    var pendingThreadDone: CompletableDeferred<DataResult<ThreadActionResult>>? = null
        private set

    override suspend fun markThreadDone(
        serverId: ServerId?,
        threadChannelId: ChannelId,
        frontier: InboxDoneFrontier,
    ): DataResult<ThreadActionResult> = markThreadDone(threadChannelId, frontier)

    override suspend fun markThreadDone(threadChannelId: ChannelId, frontier: InboxDoneFrontier): DataResult<ThreadActionResult> {
        val deferred = CompletableDeferred<DataResult<ThreadActionResult>>()
        pendingThreadDone = deferred
        try {
            return deferred.await()
        } finally {
            if (pendingThreadDone === deferred) pendingThreadDone = null
        }
    }
}

private const val HoldChannelId = "channel-1"
private const val HoldDmId = "dm-1"
private const val HoldThreadId = "thread-1"

private fun holdRowItem(
    kind: ActivityDoneRowKind,
    marker: String?,
    doneFrontierSeq: String?,
    doneFrontierSeqPresent: Boolean,
    latestMessageId: String,
): InboxItem =
    when (kind) {
        ActivityDoneRowKind.Channel ->
            activityItem(HoldChannelId, unreadCount = 1).copy(
                lastMessageId = MessageId(latestMessageId),
                latestActivityMessageId = MessageId(latestMessageId),
                readStateLatestActivitySeq = marker,
                latestActivitySeq = marker ?: doneFrontierSeq,
                doneFrontierSeq = doneFrontierSeq,
                doneFrontierSeqPresent = doneFrontierSeqPresent,
            )
        ActivityDoneRowKind.Dm ->
            activityItem(HoldDmId, unreadCount = 1).copy(
                key = "dm:$HoldDmId",
                kind = InboxItemKind.DirectMessage,
                lastMessageId = MessageId(latestMessageId),
                latestActivityMessageId = MessageId(latestMessageId),
                readStateLatestActivitySeq = marker,
                latestActivitySeq = marker ?: doneFrontierSeq,
                doneFrontierSeq = doneFrontierSeq,
                doneFrontierSeqPresent = doneFrontierSeqPresent,
            )
        ActivityDoneRowKind.Thread ->
            threadItem(HoldThreadId, unreadCount = 1).copy(
                parentMessageId = MessageId(latestMessageId),
                latestActivityMessageId = MessageId(latestMessageId),
                readStateLatestActivitySeq = marker,
                latestActivitySeq = marker ?: doneFrontierSeq,
                doneFrontierSeq = doneFrontierSeq,
                doneFrontierSeqPresent = doneFrontierSeqPresent,
            )
    }

private fun holdStreamChannelId(kind: ActivityDoneRowKind): String =
    when (kind) {
        ActivityDoneRowKind.Channel -> HoldChannelId
        ActivityDoneRowKind.Dm -> HoldDmId
        ActivityDoneRowKind.Thread -> HoldThreadId
    }

private fun holdLiveMessageIntent(kind: ActivityDoneRowKind, quiet: Boolean, seq: Long): SharedActivityIntent.ApplyRealtimeEvent {
    val streamChannelId = holdStreamChannelId(kind)
    val context =
        when (kind) {
            ActivityDoneRowKind.Channel -> MessageConversationContext(channelKind = ConversationKind.Channel)
            ActivityDoneRowKind.Dm -> MessageConversationContext(channelKind = ConversationKind.DirectMessage)
            ActivityDoneRowKind.Thread ->
                MessageConversationContext(
                    channelKind = ConversationKind.Thread,
                    parentChannelId = ChannelId("parent-channel"),
                )
        }
    val base =
        message("live-$seq", channelId = streamChannelId, authorId = if (quiet) "system" else "user-2", seq = seq)
            .copy(
                conversationContext = context,
                parentMessageId = if (kind == ActivityDoneRowKind.Thread) MessageId("parent-1") else null,
            )
    return if (quiet) {
        SharedActivityIntent.ApplyRealtimeEvent(
            MessageNew(
                base.copy(
                    messageType = MessageType.System,
                    author = base.author.copy(kind = MemberKind.System),
                    quietForPeople = true,
                ),
                systemProvenance =
                    MessageSystemProvenance(
                        systemSubtype = "task.created_summary",
                        causalActorType = "agent",
                        causalActorId = "agent-1",
                        countsUnread = true,
                        quietForPeople = true,
                    ),
            )
        )
    } else {
        SharedActivityIntent.ApplyRealtimeEvent(MessageNew(base))
    }
}

private fun ActivityDoneHoldKind?.toContractName(): String = this?.wireValue ?: "none"

@OptIn(ExperimentalCoroutinesApi::class)
private fun TestScope.runDoneFrontierHoldCase(case: ActivityDoneContractCase): List<String> {
    val given = case.given.row!!
    val initialRow =
        holdRowItem(
            kind = given.kind,
            marker = given.marker,
            doneFrontierSeq = given.doneFrontierSeq,
            doneFrontierSeqPresent = given.doneFrontierSeqPresent,
            latestMessageId = given.latestMessageId!!,
        )
    val inbox = GatedHoldInbox(snapshot(listOf(initialRow), serverId = DoneServerId))
    val conversations = GatedHoldConversations()
    val store =
        activityStore(
            scope = backgroundScope,
            inboxRepository = inbox,
            conversationRepository = conversations,
            authStore = InMemoryRaftAuthSessionStore(sampleSession(userId = DoneViewerId, serverId = DoneServerId)),
            realtimeBackgroundRefreshIntervalMillis = 60_000L,
            nowMillis = { testScheduler.currentTime },
        )
    store.dispatch(SharedActivityIntent.LoadInitial)
    runCurrent()
    if (store.state.value.items.none { it.key == initialRow.key }) {
        return listOf("the harness did not load the given row")
    }

    fun advanceTo(atMs: Long) {
        val delta = atMs - testScheduler.currentTime
        if (delta > 0L) advanceTimeBy(delta)
        runCurrent()
    }

    val failures = mutableListOf<String>()
    fun check(where: String, expectedShown: Boolean?, expectedHold: String?) {
        if (expectedShown != null) {
            val actualShown = store.state.value.items.any { it.key == initialRow.key }
            if (actualShown != expectedShown) {
                failures += "$where: shown: expected $expectedShown, got $actualShown"
            }
        }
        if (expectedHold != null) {
            val actualHold = store.doneHoldKindForTest(initialRow.key).toContractName()
            if (actualHold != expectedHold) {
                failures += "$where: hold: expected $expectedHold, got $actualHold"
            }
        }
    }

    var liveSeq = 10_000L
    case.steps.forEachIndexed { index, step ->
        when (step) {
            is ActivityDoneStep.MarkDone -> {
                advanceTo(step.atMs)
                val currentRow =
                    store.state.value.items.firstOrNull { it.key == initialRow.key }
                        ?: return listOf("step ${index + 1}: row not shown for markDone")
                store.dispatch(SharedActivityIntent.MarkDone(currentRow))
                runCurrent()
            }
            is ActivityDoneStep.WriteCommits -> {
                advanceTo(step.atMs)
                if (given.kind == ActivityDoneRowKind.Thread) {
                    val deferred =
                        conversations.pendingThreadDone
                            ?: return listOf("step ${index + 1}: no in-flight thread Done write to commit")
                    deferred.complete(DataResult.Content(ThreadActionResult(ChannelId(HoldThreadId), changed = true)))
                } else {
                    val deferred =
                        inbox.pendingDone
                            ?: return listOf("step ${index + 1}: no in-flight inbox Done write to commit")
                    deferred.complete(DataResult.Content(InboxDoneResult(ChannelId(holdStreamChannelId(given.kind)))))
                }
                runCurrent()
            }
            is ActivityDoneStep.WriteFails -> {
                advanceTo(step.atMs)
                val failure = DataResult.Error(ScreenError("done_failed"))
                if (given.kind == ActivityDoneRowKind.Thread) {
                    val deferred =
                        conversations.pendingThreadDone
                            ?: return listOf("step ${index + 1}: no in-flight thread Done write to fail")
                    deferred.complete(failure)
                } else {
                    val deferred =
                        inbox.pendingDone
                            ?: return listOf("step ${index + 1}: no in-flight inbox Done write to fail")
                    deferred.complete(failure)
                }
                runCurrent()
            }
            is ActivityDoneStep.Answer -> {
                advanceTo(step.atMs)
                if (inbox.pendingLoad == null) {
                    store.dispatch(SharedActivityIntent.PullRefresh)
                    runCurrent()
                }
                val pending = inbox.pendingLoad ?: return listOf("step ${index + 1}: the store started no list read to answer")
                val answeredRow =
                    holdRowItem(
                        kind = given.kind,
                        marker = step.row.marker,
                        doneFrontierSeq = step.row.doneFrontierSeq,
                        doneFrontierSeqPresent = step.row.doneFrontierSeqPresent,
                        latestMessageId = step.row.latestMessageId,
                    )
                pending.complete(snapshot(listOf(answeredRow), serverId = DoneServerId))
                runCurrent()
            }
            is ActivityDoneStep.LiveMessage -> {
                advanceTo(step.atMs)
                store.dispatch(holdLiveMessageIntent(given.kind, quiet = step.quiet, seq = ++liveSeq))
                runCurrent()
            }
            is ActivityDoneStep.SyncConversation -> return listOf("step ${index + 1}: syncConversation is not a done_frontier_hold act")
        }
        case.checkpoints.filter { it.afterStep == index + 1 }.forEach { checkpoint ->
            check("after step ${index + 1}", checkpoint.shown, checkpoint.hold)
        }
    }
    check("at the end", case.expect!!.shown, case.expect.hold)
    return failures
}
