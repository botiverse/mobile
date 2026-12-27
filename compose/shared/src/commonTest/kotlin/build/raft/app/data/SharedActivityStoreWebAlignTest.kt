package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.model.MessageId
import build.raft.app.model.MessageMention
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageType
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.ReadStateV1Fact
import build.raft.app.network.sync.ReadStateV1ProductionOwner
import build.raft.app.network.sync.ReplyPreview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #proj-mobile:#163: Web-aligned Activity realtime updates (unlisted followed-thread insert,
 * unfollowed-thread skip, sync_inbox_rows reload suppression, hidden-tab in-place maintenance,
 * sync-row drift checks, and foreground sync telemetry).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreWebAlignTest {
    private val owner =
        ProcessActivityUnreadOwner(environmentId = "https://api.example.test", accountId = "user-1", serverId = "server-1")

    private class RecordingInbox(
        private val lists: List<InboxSnapshot>,
        private val rowAnswers: Map<String, InboxItem> = emptyMap(),
    ) : InboxRepository by FakeInboxRepository(lists) {
        val listReads = mutableListOf<InboxFetchReason?>()
        val rowReads = mutableListOf<List<String>>()

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
            listReads += currentCoroutineContext()[InboxFetchReasonContext]?.reason
            return DataResult.Content(lists.getOrElse(listReads.size - 1) { lists.last() })
        }

        override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
            rowReads += rowIds
            val found = rowIds.mapNotNull { rowAnswers[it] }
            return if (found.isEmpty()) {
                DataResult.Empty(EmptyReason.NoInboxItems)
            } else {
                DataResult.Content(snapshot(found))
            }
        }
    }

    private fun threadUpdatedFrame(
        threadId: String = "thread-new",
        parentMessageId: String = "parent-msg-1",
        parentChannelId: String = "ch-parent",
        parentChannelType: String = "channel",
        replyId: String = "r-21",
        seq: Long = 21L,
        replyCount: Int = 3,
        senderId: String = "user-2",
        senderType: String = "user",
        createdAt: String = "2026-11-24T10:00:00.000Z",
        mentions: List<MessageMention> = emptyList(),
        messageType: MessageType = MessageType.Chat,
    ): ThreadUpdated =
        ThreadUpdated(
            parentMessageId = MessageId(parentMessageId),
            threadChannelId = ChannelId(threadId),
            replyCount = replyCount,
            lastReplyAt = createdAt,
            participantIds = listOf(MemberId("user-1"), MemberId(senderId)),
            latestReply =
                ReplyPreview(
                    messageId = replyId,
                    seq = seq,
                    content = "reply $replyId",
                    senderId = senderId,
                    senderType = senderType,
                    senderName = senderId,
                    createdAt = createdAt,
                ),
            latestReplyMentions = mentions,
            parentChannelId = ChannelId(parentChannelId),
            parentChannelType = parentChannelType,
            latestReplyChannelType = "thread",
            latestReplyMessageType = messageType,
        )

    private fun knownFollowed(
        threadId: String = "thread-new",
        parentMessageId: String = "parent-msg-1",
        parentChannelId: String = "ch-parent",
        parentChannelType: String = "channel",
        replyCount: Int = 2,
        unreadCount: Int = 0,
        latestActivitySeq: String = "20",
        parentInHistory: Boolean? = true,
    ) =
        ActivityKnownFollowedThread(
            threadChannelId = threadId,
            parentMessageId = parentMessageId,
            parentChannelId = parentChannelId,
            parentChannelName = "general",
            parentChannelType = parentChannelType,
            parentMessagePreview = "Parent message text",
            parentMessageSenderId = "user-3",
            parentMessageSenderKind = MemberKind.Human,
            parentInHistory = parentInHistory,
            latestActivitySeq = latestActivitySeq,
            replyCount = replyCount,
            unreadCount = unreadCount,
        )

    private fun knownParentChannel(
        id: String = "ch-parent",
        type: String = "channel",
        archived: Boolean = false,
    ) = ActivityKnownParentChannel(id = id, name = "general", type = type, archived = archived)

    private fun syncChanges(vararg changes: String): List<RaftSyncInboxRowChange> =
        parseSyncChangesPage(syncChangesBody("c1.1.1", changes = changes.toList()))!!
            .changes
            .filterIsInstance<RaftSyncInboxRowChange>()

    private fun TestScope.settle() {
        runCurrent()
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1_000L)
        runCurrent()
    }

    @Test
    fun unlistedFollowedThreadReplyInsertsRowInPlaceWithoutReloadOrSyncPull() = runTest {
        val existingRow =
            activityItem("ch-1", unreadCount = 1).copy(
                latestActivitySeq = "10",
                readStateLatestActivitySeq = "10",
                lastMessageAt = "2026-11-24T09:00:00.000Z",
            )
        val inbox = RecordingInbox(listOf(snapshot(listOf(existingRow))))
        val syncHints = mutableListOf<Pair<String, String>>()
        val checks = mutableListOf<ActivityInPlaceCheck>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { true },
                onSyncPullHint = { serverId, reason -> syncHints += serverId to reason },
                inPlaceCheckSink = { _, check -> checks += check },
                knownThreadContext = { _, threadId, _, _ ->
                    if (threadId == "thread-new") {
                        ActivityUnlistedThreadContext(
                            follow = ActivityKnownThreadFollow.Followed,
                            followed = knownFollowed(),
                            parentChannel = knownParentChannel(),
                        )
                    } else {
                        ActivityUnlistedThreadContext()
                    }
                },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(1, inbox.listReads.size)

        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(threadUpdatedFrame()))
        settle()

        assertEquals(1, inbox.listReads.size, "inserted in place: no full inbox reload")
        assertTrue(syncHints.isEmpty(), "inserted in place: no sync pull needed")
        assertEquals(listOf("thread:thread-new", "channel:ch-1"), store.state.value.items.map { it.key })
        val inserted = store.state.value.items.first()
        assertEquals(InboxItemKind.Thread, inserted.kind)
        assertEquals("21", inserted.latestActivitySeq)
        assertEquals(1, inserted.unreadCount)
        assertEquals(3, inserted.replyCount)
        assertEquals("Parent message text", inserted.parentMessagePreview)
        assertEquals(2 to 2, store.state.value.snapshot!!.totalCount to store.state.value.snapshot!!.totalUnreadCount)

        // Confirming sync_inbox_rows upsert judges the inserted row instead of expiring.
        val syncRow =
            """{"kind":"thread","threadChannelId":"thread-new","parentMessageId":"parent-msg-1",""" +
                """"parentChannelId":"ch-parent","parentChannelName":"general","parentChannelType":"channel",""" +
                """"parentMessagePreview":"Parent message text","latestActivityMessageId":"r-21",""" +
                """"latestActivityPreview":"reply r-21","latestActivityAt":"2026-11-24T10:00:00.000Z",""" +
                """"latestActivitySeq":"21","replyCount":3,"unreadCount":1,"hasMention":false,"isFollowing":true}"""
        val outcome = store.applySyncInboxRows("server-1", syncChanges(syncInboxRowUpsert(5, "thread-new", syncRow)))
        assertEquals(setOf("thread-new"), assertIs<RaftSyncInboxRowsOutcome.Applied>(outcome).settledIds)
        val judged = checks.single { it.scope == ActivityInPlaceScopeSyncRow }
        assertEquals("thread:thread-new", judged.entityId)
        assertEquals(false, judged.rowExisted)
        assertEquals(ActivityInPlaceRereadInserted, judged.reread)
        assertEquals(ActivityInPlaceScopeSyncRow, judged.scope)
        assertEquals("match", judged.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, judged.outcome)
    }

    @Test
    fun unlistedUnfollowedThreadReplySkipsReloadAndFlagsUnexpectedAppearanceAsConflict() = runTest {
        val existingRow =
            activityItem("ch-1", unreadCount = 0).copy(
                latestActivitySeq = "10",
                readStateLatestActivitySeq = "10",
                lastMessageAt = "2026-11-24T09:00:00.000Z",
            )
        val inbox = RecordingInbox(listOf(snapshot(listOf(existingRow), hasMore = false)))
        val syncHints = mutableListOf<Pair<String, String>>()
        val checks = mutableListOf<ActivityInPlaceCheck>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { true },
                onSyncPullHint = { serverId, reason -> syncHints += serverId to reason },
                inPlaceCheckSink = { _, check -> checks += check },
                knownThreadContext = { _, _, _, _ ->
                    ActivityUnlistedThreadContext(
                        follow = ActivityKnownThreadFollow.NotFollowed,
                        parentMessage = ActivityKnownParentMessage(senderId = "user-9", senderKind = MemberKind.Human),
                    )
                },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(threadUpdatedFrame(threadId = "thread-unfollowed")))
        settle()

        assertEquals(1, inbox.listReads.size, "unfollowed thread that cannot list skips reload")
        assertTrue(syncHints.isEmpty(), "unfollowed thread that cannot list skips sync pull")
        assertEquals(listOf("channel:ch-1"), store.state.value.items.map { it.key })

        // If sync unexpectedly brings the skipped row anyway, drift check records a conflict.
        val unexpectedRow =
            """{"kind":"thread","threadChannelId":"thread-unfollowed","parentMessageId":"parent-msg-1",""" +
                """"parentChannelId":"ch-parent","parentChannelName":"general","parentChannelType":"channel",""" +
                """"latestActivityMessageId":"r-21","latestActivityPreview":"reply r-21",""" +
                """"latestActivityAt":"2026-11-24T10:00:00.000Z","latestActivitySeq":"21","replyCount":3,"unreadCount":1}"""
        store.applySyncInboxRows("server-1", syncChanges(syncInboxRowUpsert(6, "thread-unfollowed", unexpectedRow)))
        val conflict = checks.single()
        assertEquals("thread:thread-unfollowed", conflict.entityId)
        assertEquals("appeared", conflict.result)
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, conflict.outcome)
        assertEquals(ActivityInPlaceRereadUnfollowed, conflict.reread)
        assertEquals(ActivityInPlaceScopeSyncRow, conflict.scope)
    }

    @Test
    fun unfollowedThreadWithMentionOrAuthoredParentDoesNotSkip() {
        val baseReply = message("r-1", channelId = "thread-1", authorId = "user-2", seq = 10L)
        val otherParent = ActivityKnownParentMessage(senderId = "user-3", senderKind = MemberKind.Human)
        val ownParent = ActivityKnownParentMessage(senderId = "user-1", senderKind = MemberKind.Human)

        assertNull(
            threadReplyMayListUnfollowed(
                viewerId = "user-1",
                reply = baseReply,
                follow = ActivityKnownThreadFollow.NotFollowed,
                parentChannelType = "channel",
                replyChannelType = "thread",
                parentMessage = otherParent,
                filter = InboxFilter.All,
                listComplete = true,
            ),
            "plain non-follower on complete All list cannot list"
        )
        assertEquals(
            ActivityUnfollowedListingCause.Mentioned,
            threadReplyMayListUnfollowed(
                viewerId = "user-1",
                reply = baseReply.copy(mentions = listOf(MessageMention(type = "user", id = "user-1"))),
                follow = ActivityKnownThreadFollow.NotFollowed,
                parentChannelType = "channel",
                replyChannelType = "thread",
                parentMessage = otherParent,
                filter = InboxFilter.All,
                listComplete = true,
            ),
        )
        assertEquals(
            ActivityUnfollowedListingCause.Authored,
            threadReplyMayListUnfollowed(
                viewerId = "user-1",
                reply = baseReply,
                follow = ActivityKnownThreadFollow.NotFollowed,
                parentChannelType = "channel",
                replyChannelType = "thread",
                parentMessage = ownParent,
                filter = InboxFilter.All,
                listComplete = true,
            ),
        )
        assertEquals(
            ActivityUnfollowedListingCause.Overlay,
            threadReplyMayListUnfollowed(
                viewerId = "user-1",
                reply = baseReply,
                follow = ActivityKnownThreadFollow.NotFollowed,
                parentChannelType = "channel",
                replyChannelType = "thread",
                parentMessage = otherParent,
                filter = InboxFilter.All,
                listComplete = false,
            ),
        )
        assertNull(
            threadReplyMayListUnfollowed(
                viewerId = "user-1",
                reply = baseReply,
                follow = ActivityKnownThreadFollow.NotFollowed,
                parentChannelType = "channel",
                replyChannelType = "thread",
                parentMessage = otherParent,
                filter = InboxFilter.Unread,
                listComplete = false,
            ),
            "Unread has no unfollowed overlay even when hasMore is true"
        )
    }

    @Test
    fun absentMessageAndDmCreatedWithSyncInboxRowsUseSyncPullWithoutFullInboxReload() = runTest {
        val existingRow = activityItem("ch-1", unreadCount = 0).copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")
        val inbox = RecordingInbox(listOf(snapshot(listOf(existingRow))))
        val syncHints = mutableListOf<Pair<String, String>>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { true },
                onSyncPullHint = { serverId, reason -> syncHints += serverId to reason },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(1, inbox.listReads.size)

        // Absent channel message -> sync pull hint only, zero full /api/channels/inbox reloads.
        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-1", channelId = "ch-missing", seq = 50L))))
        // DirectMessageCreated -> sync pull hint only, zero full /api/channels/inbox reloads.
        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(DirectMessageCreated(channelId = ChannelId("dm-new"))))
        settle()

        assertEquals(1, inbox.listReads.size, "no full inbox reload when sync_inbox_rows_v0 is on")
        assertEquals(
            listOf("server-1" to "message_absent", "server-1" to "dm_new"),
            syncHints,
        )
    }

    @Test
    fun hiddenActivityMaintainsRowsAndBadgeInPlaceWithoutSummaryOrForegroundInboxReloads() = runTest {
        val foreground = MutableStateFlow(true)
        val summaryReads = mutableListOf<InboxFetchReason?>()
        val summary =
            ProcessActivityUnreadStore(
                fetchSummary = { _, _ ->
                    summaryReads += currentCoroutineContext()[InboxFetchReasonContext]?.reason
                    DataResult.Content(ActivityUnreadSummarySnapshot(totalUnreadCount = 99, totalCount = 99))
                },
                ownerResolver = { serverId -> owner.takeIf { it.serverId == serverId } },
                scope = backgroundScope,
                throttleMillis = 2_500L,
                nowMillis = { testScheduler.currentTime },
                appForeground = foreground,
            )
        val initialRow =
            activityItem("ch-1", unreadCount = 1).copy(
                latestActivitySeq = "10",
                readStateLatestActivitySeq = "10",
                lastMessageAt = "2026-11-24T09:00:00.000Z",
            )
        val inbox = RecordingInbox(listOf(snapshot(listOf(initialRow))))
        val syncHints = mutableListOf<Pair<String, String>>()
        val activity =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                appForeground = foreground,
                onSummaryFact = summary::submitFact,
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { true },
                onSyncPullHint = { serverId, reason -> syncHints += serverId to reason },
            )
        summary.followAppLifecycle()
        summary.deriveBadgeFromList(
            derives = { activity.state.value.derivesBadgeFor(it) },
            owns = { activity.ownsBadgeFor(it) },
        )
        activity.dispatch(SharedActivityIntent.SurfaceActive(false))
        activity.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(1, inbox.listReads.size)
        assertEquals(1, summary.currentProjection(ServerId("server-1")).totalUnreadCount)

        // User is on Home tab (Activity hidden): live message patches row in place and updates badge.
        activity.dispatch(
            SharedActivityIntent.ApplyRealtimeSummaryEvent(
                MessageNew(message("m-11", channelId = "ch-1", seq = 11L, timestamp = "2026-11-24T09:05:00.000Z")),
                activeConversationId = null,
                primarySurfaceVisible = true,
            )
        )
        // New DM while hidden requests sync pull instead of full inbox reload.
        activity.dispatch(
            SharedActivityIntent.ApplyRealtimeSummaryEvent(
                DirectMessageCreated(channelId = ChannelId("dm-2")),
                activeConversationId = null,
                primarySurfaceVisible = true,
            )
        )
        // Foreground return with sync_inbox_rows_v0 on does not fire redundant /api/channels/inbox or limit=1.
        foreground.value = false
        runCurrent()
        foreground.value = true
        summary.onForeground(ServerId("server-1"), epoch = 1L, reason = "app_shell_resume")
        settle()

        assertEquals("11", activity.state.value.items.single().latestActivitySeq, "hidden row stayed in sync")
        assertEquals(2, activity.state.value.items.single().unreadCount)
        assertEquals(2, summary.currentProjection(ServerId("server-1")).totalUnreadCount)
        assertEquals(1, inbox.listReads.size, "no redundant foreground/realtime inbox reload")
        assertEquals(emptyList<InboxFetchReason?>(), summaryReads, "no limit=1 summary storm")
        assertEquals(listOf("server-1" to "dm_new"), syncHints)

        // Sync inbox_row confirming seq 11 does not double-count unread.
        activity.applySyncInboxRows(
            "server-1",
            syncChanges(syncInboxRowUpsert(5, "ch-1", syncInboxChannelRow("ch-1", "11", unread = 2, at = "2026-11-24T09:05:00.000Z"))),
        )
        runCurrent()
        assertEquals(2, activity.state.value.totalUnreadCount)
        assertEquals(2, summary.currentProjection(ServerId("server-1")).totalUnreadCount)
    }

    @Test
    fun syncInboxRowsJudgesPendingInPlaceDriftExpectationsInsteadOfExpiring() = runTest {
        val row = activityItem("ch-1", unreadCount = 0).copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")
        val inbox = RecordingInbox(listOf(snapshot(listOf(row)), snapshot(listOf(row.copy(latestActivitySeq = "11", unreadCount = 1)))))
        val checks = mutableListOf<ActivityInPlaceCheck>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { true },
                inPlaceCheckSink = { _, check -> checks += check },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        // Patch row in place (creates pending expectation at seq 11, unread 1).
        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-11", channelId = "ch-1", seq = 11L))))
        runCurrent()
        assertEquals(0, checks.size)

        // Sync upsert matches -> judged immediately with scope=sync_row, expectation consumed.
        store.applySyncInboxRows("server-1", syncChanges(syncInboxRowUpsert(1, "ch-1", syncInboxChannelRow("ch-1", "11", unread = 1))))
        val match = checks.single()
        assertEquals("channel:ch-1", match.entityId)
        assertEquals("match", match.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, match.outcome)
        assertEquals(ActivityInPlaceScopeSyncRow, match.scope)
        assertEquals("sync_inbox_rows", match.fetchReason)

        // Advancing past 90 s TTL + full pull does NOT emit a stale expired check.
        advanceTimeBy(ActivityInPlaceCheckTtlMillis + 5_000L)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(checks.none { it.result == "expired" }, "consumed expectation must not expire later")
        assertEquals(1, checks.count { it.scope == ActivityInPlaceScopeSyncRow }, "consumed sync_row expectation must not re-fire")

        // Mismatched sync upsert emits conflict (sampleRate = 1).
        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-12", channelId = "ch-1", seq = 12L))))
        runCurrent()
        store.applySyncInboxRows("server-1", syncChanges(syncInboxRowUpsert(2, "ch-1", syncInboxChannelRow("ch-1", "12", unread = 4))))
        val conflict = checks.last()
        assertEquals("unread", conflict.result)
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, conflict.outcome)
        assertEquals(1, conflict.sampleRate)
        assertEquals(ActivityInPlaceScopeSyncRow, conflict.scope)
    }

    @Test
    fun foregroundSyncUpdatedTraceAttrsAndEngineInboxRowCountMatchContract() = runTest {
        val telemetry =
            ActivityForegroundSyncUpdated(
                serverId = "server-1",
                durationMillis = 142L,
                inboxRowsApplied = 3,
                syncedOk = true,
                timestampMillis = 1_700_000L,
                inboxRowsReceived = 5,
                inboxRowsNotAppliedPages = 1,
            )
        val attrs = telemetry.stateTransitionTraceAttrs()
        val key = attrs.getValue("key").jsonObject
        assertEquals("inbox", key.getValue("domain").jsonPrimitive.content)
        assertEquals("activity:foreground_sync_updated", key.getValue("event").jsonPrimitive.content)
        assertEquals("applied", key.getValue("outcome").jsonPrimitive.content)
        assertEquals("server:server-1", key.getValue("entityId").jsonPrimitive.content)
        val meta = attrs.getValue("meta").jsonObject
        assertEquals("duration_ms=142;inbox_rows_applied=3;inbox_rows_received=5;inbox_rows_not_applied_pages=1;synced_ok=1", meta.getValue("outcomeDetail").jsonPrimitive.content)
        assertEquals(3L, meta.getValue("touched").jsonPrimitive.long)
        assertEquals(1_700_000L, meta.getValue("timestamp").jsonPrimitive.long)
        assertEquals("142", attrs.getValue("duration_ms").jsonPrimitive.content)
        assertEquals("3", attrs.getValue("inbox_rows_applied").jsonPrimitive.content)
        assertEquals("5", attrs.getValue("inbox_rows_received").jsonPrimitive.content)
        assertEquals("1", attrs.getValue("inbox_rows_not_applied_pages").jsonPrimitive.content)
        assertEquals("true", attrs.getValue("synced_ok").jsonPrimitive.content)

        // Failed pull sets outcome=failed and synced_ok=false.
        val failedAttrs = telemetry.copy(inboxRowsApplied = 0, syncedOk = false).stateTransitionTraceAttrs()
        assertEquals("failed", failedAttrs.getValue("key").jsonObject.getValue("outcome").jsonPrimitive.content)
        assertEquals("false", failedAttrs.getValue("synced_ok").jsonPrimitive.content)

        // Engine + router accumulate inboxRowsApplied across synced pages.
        val cursors = RaftSyncCursorStore(SyncTestPreferences())
        cursors.write(syncTestScope, "c1.1.1")
        val targets =
            object : RaftSyncStoreTargets {
                override fun rosterServer(serverId: String): build.raft.app.model.ServerSummary? = null
                override suspend fun supersedeRosterLoad(serverId: String, reason: String) = Unit
                override fun machineNames(serverId: String): Map<String, String> = emptyMap()
                override suspend fun applyRosterRows(serverId: String, upserts: List<build.raft.app.model.MemberProfile>, deletes: List<Pair<MemberId, MemberKind>>) = Unit
                override suspend fun applyMachineRows(serverId: String, upserts: List<ComputerSummary>, deletes: Set<String>) = Unit
                override fun refreshHome(serverId: String, reason: String) = Unit
                override fun refreshActivity(serverId: String, reason: String) = Unit
                override suspend fun applyInboxRows(serverId: String, changes: List<RaftSyncInboxRowChange>): RaftSyncInboxRowsOutcome =
                    RaftSyncInboxRowsOutcome.Applied(changes.mapTo(linkedSetOf()) { it.id })
                override suspend fun applyRemoteDone(serverId: String, channelId: String, doneFrontierSeq: String?) = ActivityRemoteDoneOutcome.Removed
                override suspend fun refreshChannelMembers(serverId: String, channelIds: Set<String>?, reason: String) =
                    RaftSyncChannelMembersRefreshResult.AllSucceeded
                override suspend fun reloadRoster(serverId: String, reason: String) = RaftSyncSnapshotRead.Taken
                override suspend fun reloadMachines(serverId: String, reason: String) = RaftSyncSnapshotRead.Taken
                override suspend fun applyMessageRows(serverId: String, messages: List<build.raft.app.model.Message>) = Unit
            }
        val api =
            ScriptedSyncChangesApi(
                syncPage(
                    syncChangesBody(
                        "c1.2.1",
                        hasMore = true,
                        changes = listOf(syncInboxRowUpsert(2, "ch-1", syncInboxChannelRow("ch-1", "2"))),
                    )
                ),
                syncPage(
                    syncChangesBody(
                        "c1.4.1",
                        hasMore = false,
                        changes =
                            listOf(
                                syncInboxRowUpsert(3, "ch-2", syncInboxChannelRow("ch-2", "3")),
                                syncInboxRowDelete(4, "ch-3", "4"),
                            ),
                    )
                ),
            )
        val result =
            RaftSyncChangesEngine(
                api = api,
                cursors = cursors,
                sink = RaftSyncChangesStoreRouter(targets),
            ).pull(syncTestScope, trigger = "foreground")
        val synced = assertIs<RaftSyncPullResult.Synced>(result)
        assertEquals(3, synced.inboxRowsApplied)
        assertEquals(3, synced.inboxRowsReceived)
        assertEquals(0, synced.inboxRowsNotAppliedPages)
        assertEquals(2, synced.pages)
    }

    @Test
    fun foregroundSyncUpdatedCarriesTransportFactsAndWhetherTheAppLeftDuringThePull() {
        // #proj-mobile:#602
        val failed =
            activityForegroundSyncUpdatedOf(
                serverId = "server-1",
                durationMillis = 40L,
                outcome =
                    RaftSyncPullOutcome(
                        result = RaftSyncPullResult.Failed(code = "http_0", cursorKept = true),
                        timing = RaftSyncPullTiming(pullDurationMillis = 30L),
                        failureTransport = RaftSyncFetchTransport(kind = "reset", reusedConnection = true),
                    ),
                timestampMillis = 1_700_000L,
                backgroundedDuring = false,
            ).stateTransitionTraceAttrs()
        assertEquals("http_0", failed.getValue("failure_code").jsonPrimitive.content)
        assertEquals("reset", failed.getValue("transport_kind").jsonPrimitive.content)
        assertEquals("true", failed.getValue("reused_connection").jsonPrimitive.content)
        assertEquals("false", failed.getValue("backgrounded_during").jsonPrimitive.content)
        assertEquals(
            "duration_ms=40;inbox_rows_applied=0;inbox_rows_received=0;inbox_rows_not_applied_pages=0;synced_ok=0;failure_code=http_0;cursor_kept=1;mutex_wait_ms=0;snapshot_jitter_ms=0;" +
                "pull_duration_ms=30;transport_kind=reset;reused_connection=1;backgrounded_during=0",
            failed.getValue("meta").jsonObject.getValue("outcomeDetail").jsonPrimitive.content,
        )

        val cancelled =
            activityForegroundSyncUpdatedOf(
                serverId = "server-1",
                durationMillis = 900L,
                outcome = RaftSyncPullOutcome(result = RaftSyncPullResult.Failed(code = SYNC_CHANGES_FAILURE_CANCELLED, cursorKept = true)),
                timestampMillis = 1_700_001L,
                backgroundedDuring = true,
            ).stateTransitionTraceAttrs()
        assertEquals("cancelled", cancelled.getValue("failure_code").jsonPrimitive.content)
        assertNull(cancelled["transport_kind"])
        assertNull(cancelled["reused_connection"])
        assertEquals("true", cancelled.getValue("backgrounded_during").jsonPrimitive.content)
        assertNull(failed["not_sent_reason"])

        val notSent =
            activityForegroundSyncUpdatedOf(
                serverId = "server-1",
                durationMillis = 60L,
                outcome =
                    RaftSyncPullOutcome(
                        result = RaftSyncPullResult.Failed(code = SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED, cursorKept = true),
                        failureTransport =
                            RaftSyncFetchTransport(
                                kind = null,
                                reusedConnection = null,
                                notSentReason = SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED,
                            ),
                    ),
                timestampMillis = 1_700_001L,
                backgroundedDuring = false,
            ).stateTransitionTraceAttrs()
        assertEquals("auth_refresh_failed", notSent.getValue("failure_code").jsonPrimitive.content)
        assertEquals("auth_refresh_failed", notSent.getValue("not_sent_reason").jsonPrimitive.content)
        assertNull(notSent["transport_kind"])

        // A synced pull never reports transport facts, even if the outcome had some.
        val synced =
            activityForegroundSyncUpdatedOf(
                serverId = "server-1",
                durationMillis = 900L,
                outcome =
                    RaftSyncPullOutcome(
                        result = RaftSyncPullResult.Synced(pages = 1, changes = 0, firstSync = false, resetReason = null, truncated = false),
                        failureTransport = RaftSyncFetchTransport(kind = "reset", reusedConnection = true),
                    ),
                timestampMillis = 1_700_002L,
            ).stateTransitionTraceAttrs()
        assertNull(synced["transport_kind"])
        assertNull(synced["reused_connection"])
        assertNull(synced["backgrounded_during"])
    }

    @Test
    fun foregroundSyncUpdatedIncludesFailureCodeAndTimingBreakdownWhenProvided() {
        val syncedOutcome =
            RaftSyncPullOutcome(
                result =
                    RaftSyncPullResult.Synced(
                        pages = 2,
                        changes = 5,
                        firstSync = true,
                        resetReason = "too_old",
                        truncated = false,
                        inboxResetReason = "gap_detected",
                        inboxRowsApplied = 4,
                        inboxRowsReceived = 5,
                        inboxRowsNotAppliedPages = 1,
                    ),
                timing =
                    RaftSyncPullTiming(
                        mutexWaitMillis = 120L,
                        snapshotJitterMillis = 4_500L,
                        pullDurationMillis = 5_100L,
                    ),
            )
        val syncedAttrs =
            activityForegroundSyncUpdatedOf(
                serverId = "server-1",
                durationMillis = 5_220L,
                outcome = syncedOutcome,
                timestampMillis = 1_700_000L,
            ).stateTransitionTraceAttrs()
        assertEquals("applied", syncedAttrs.getValue("key").jsonObject.getValue("outcome").jsonPrimitive.content)
        assertEquals("5220", syncedAttrs.getValue("duration_ms").jsonPrimitive.content)
        assertEquals("4", syncedAttrs.getValue("inbox_rows_applied").jsonPrimitive.content)
        assertEquals("5", syncedAttrs.getValue("inbox_rows_received").jsonPrimitive.content)
        assertEquals("1", syncedAttrs.getValue("inbox_rows_not_applied_pages").jsonPrimitive.content)
        assertEquals("true", syncedAttrs.getValue("synced_ok").jsonPrimitive.content)
        assertNull(syncedAttrs["failure_code"])
        assertNull(syncedAttrs["cursor_kept"])
        assertEquals("120", syncedAttrs.getValue("mutex_wait_ms").jsonPrimitive.content)
        assertEquals("4500", syncedAttrs.getValue("snapshot_jitter_ms").jsonPrimitive.content)
        assertEquals("5100", syncedAttrs.getValue("pull_duration_ms").jsonPrimitive.content)
        assertEquals("2", syncedAttrs.getValue("pages").jsonPrimitive.content)
        assertEquals("true", syncedAttrs.getValue("first_sync").jsonPrimitive.content)
        assertEquals("too_old", syncedAttrs.getValue("reset_reason").jsonPrimitive.content)
        assertEquals("gap_detected", syncedAttrs.getValue("inbox_reset_reason").jsonPrimitive.content)
        assertEquals("false", syncedAttrs.getValue("truncated").jsonPrimitive.content)
        assertEquals(
            "duration_ms=5220;inbox_rows_applied=4;inbox_rows_received=5;inbox_rows_not_applied_pages=1;synced_ok=1;mutex_wait_ms=120;snapshot_jitter_ms=4500;pull_duration_ms=5100;pages=2;first_sync=1;reset_reason=too_old;inbox_reset_reason=gap_detected;truncated=0",
            syncedAttrs.getValue("meta").jsonObject.getValue("outcomeDetail").jsonPrimitive.content,
        )

        val failedOutcome =
            RaftSyncPullOutcome(
                result = RaftSyncPullResult.Failed(code = "timeout", cursorKept = true),
                timing =
                    RaftSyncPullTiming(
                        mutexWaitMillis = 35L,
                        snapshotJitterMillis = 0L,
                        pullDurationMillis = 5_002L,
                    ),
            )
        val failedAttrs =
            activityForegroundSyncUpdatedOf(
                serverId = "server-1",
                durationMillis = 5_040L,
                outcome = failedOutcome,
                timestampMillis = 1_700_001L,
            ).stateTransitionTraceAttrs()
        assertEquals("failed", failedAttrs.getValue("key").jsonObject.getValue("outcome").jsonPrimitive.content)
        assertEquals("false", failedAttrs.getValue("synced_ok").jsonPrimitive.content)
        assertEquals("timeout", failedAttrs.getValue("failure_code").jsonPrimitive.content)
        assertEquals("true", failedAttrs.getValue("cursor_kept").jsonPrimitive.content)
        assertEquals("35", failedAttrs.getValue("mutex_wait_ms").jsonPrimitive.content)
        assertEquals("0", failedAttrs.getValue("snapshot_jitter_ms").jsonPrimitive.content)
        assertEquals("5002", failedAttrs.getValue("pull_duration_ms").jsonPrimitive.content)
        assertNull(failedAttrs["pages"])
        assertNull(failedAttrs["first_sync"])
        assertEquals(
            "duration_ms=5040;inbox_rows_applied=0;inbox_rows_received=0;inbox_rows_not_applied_pages=0;synced_ok=0;failure_code=timeout;cursor_kept=1;mutex_wait_ms=35;snapshot_jitter_ms=0;pull_duration_ms=5002",
            failedAttrs.getValue("meta").jsonObject.getValue("outcomeDetail").jsonPrimitive.content,
        )

        // Token sanitization prevents delimiters, control chars, or oversized values from corrupting outcomeDetail.
        val longReason = "r".repeat(80)
        val sanitizedAttrs =
            ActivityForegroundSyncUpdated(
                serverId = "server-1",
                durationMillis = 200L,
                inboxRowsApplied = 0,
                syncedOk = false,
                timestampMillis = 1_700_002L,
                failureCode = "http_500;bad=1\u0007 text",
                cursorKept = false,
                resetReason = "   ",
                inboxResetReason = longReason,
            ).stateTransitionTraceAttrs()
        assertEquals("http_500_bad_1__text", sanitizedAttrs.getValue("failure_code").jsonPrimitive.content)
        assertEquals("false", sanitizedAttrs.getValue("cursor_kept").jsonPrimitive.content)
        assertNull(sanitizedAttrs["reset_reason"])
        assertEquals("r".repeat(64), sanitizedAttrs.getValue("inbox_reset_reason").jsonPrimitive.content)
        assertEquals(
            "duration_ms=200;inbox_rows_applied=0;inbox_rows_received=0;inbox_rows_not_applied_pages=0;synced_ok=0;failure_code=http_500_bad_1__text;cursor_kept=0;inbox_reset_reason=${"r".repeat(64)}",
            sanitizedAttrs.getValue("meta").jsonObject.getValue("outcomeDetail").jsonPrimitive.content,
        )

        // Contended pull emits mutex_holder_trigger and mutex_holder_bg as top-level string attributes and in outcomeDetail.
        val contendedOutcome =
            RaftSyncPullOutcome(
                result = RaftSyncPullResult.Synced(pages = 1, changes = 0, firstSync = false, resetReason = null, truncated = false),
                timing =
                    RaftSyncPullTiming(
                        mutexWaitMillis = 2_400L,
                        mutexHolderTrigger = "realtime",
                        mutexHolderBackgrounded = true,
                        snapshotJitterMillis = 0L,
                        pullDurationMillis = 180L,
                    ),
            )
        val contendedAttrs =
            activityForegroundSyncUpdatedOf(
                serverId = "server-1",
                durationMillis = 2_580L,
                outcome = contendedOutcome,
                timestampMillis = 1_700_003L,
            ).stateTransitionTraceAttrs()
        assertEquals("2400", contendedAttrs.getValue("mutex_wait_ms").jsonPrimitive.content)
        assertEquals("realtime", contendedAttrs.getValue("mutex_holder_trigger").jsonPrimitive.content)
        assertEquals("true", contendedAttrs.getValue("mutex_holder_bg").jsonPrimitive.content)
        assertEquals(
            "duration_ms=2580;inbox_rows_applied=0;inbox_rows_received=0;inbox_rows_not_applied_pages=0;synced_ok=1;mutex_wait_ms=2400;mutex_holder_trigger=realtime;mutex_holder_bg=1;snapshot_jitter_ms=0;pull_duration_ms=180;pages=1;first_sync=0;truncated=0",
            contendedAttrs.getValue("meta").jsonObject.getValue("outcomeDetail").jsonPrimitive.content,
        )

        // Uncontended pull (mutexWaitMillis == 0) omits both mutex_holder_trigger and mutex_holder_bg.
        val uncontendedOutcome =
            RaftSyncPullOutcome(
                result = RaftSyncPullResult.Synced(pages = 1, changes = 0, firstSync = false, resetReason = null, truncated = false),
                timing =
                    RaftSyncPullTiming(
                        mutexWaitMillis = 0L,
                        mutexHolderTrigger = "freshness_foreground",
                        mutexHolderBackgrounded = false,
                        snapshotJitterMillis = 0L,
                        pullDurationMillis = 120L,
                    ),
            )
        val uncontendedAttrs =
            activityForegroundSyncUpdatedOf(
                serverId = "server-1",
                durationMillis = 120L,
                outcome = uncontendedOutcome,
                timestampMillis = 1_700_004L,
            ).stateTransitionTraceAttrs()
        assertEquals("0", uncontendedAttrs.getValue("mutex_wait_ms").jsonPrimitive.content)
        assertNull(uncontendedAttrs["mutex_holder_trigger"])
        assertNull(uncontendedAttrs["mutex_holder_bg"])
        assertEquals(
            "duration_ms=120;inbox_rows_applied=0;inbox_rows_received=0;inbox_rows_not_applied_pages=0;synced_ok=1;mutex_wait_ms=0;snapshot_jitter_ms=0;pull_duration_ms=120;pages=1;first_sync=0;truncated=0",
            uncontendedAttrs.getValue("meta").jsonObject.getValue("outcomeDetail").jsonPrimitive.content,
        )

        // Direct construction with mutexWaitMillis == 0 also omits mutex_holder_trigger and mutex_holder_bg.
        val directUncontendedAttrs =
            ActivityForegroundSyncUpdated(
                serverId = "server-1",
                durationMillis = 120L,
                inboxRowsApplied = 0,
                syncedOk = true,
                timestampMillis = 1_700_004L,
                mutexWaitMillis = 0L,
                mutexHolderTrigger = "reconnect",
                mutexHolderBackgrounded = true,
            ).stateTransitionTraceAttrs()
        assertNull(directUncontendedAttrs["mutex_holder_trigger"])
        assertNull(directUncontendedAttrs["mutex_holder_bg"])
        assertEquals(
            "duration_ms=120;inbox_rows_applied=0;inbox_rows_received=0;inbox_rows_not_applied_pages=0;synced_ok=1;mutex_wait_ms=0",
            directUncontendedAttrs.getValue("meta").jsonObject.getValue("outcomeDetail").jsonPrimitive.content,
        )

        // Contended pull with unknown holder visibility emits mutex_holder_trigger and omits mutex_holder_bg.
        val unknownBgAttrs =
            activityForegroundSyncUpdatedOf(
                serverId = "server-1",
                durationMillis = 400L,
                outcome =
                    RaftSyncPullOutcome(
                        result = RaftSyncPullResult.Synced(pages = 1, changes = 0, firstSync = false, resetReason = null, truncated = false),
                        timing =
                            RaftSyncPullTiming(
                                mutexWaitMillis = 300L,
                                mutexHolderTrigger = "reconnect",
                                mutexHolderBackgrounded = null,
                                snapshotJitterMillis = 0L,
                                pullDurationMillis = 100L,
                            ),
                    ),
                timestampMillis = 1_700_005L,
            ).stateTransitionTraceAttrs()
        assertEquals("reconnect", unknownBgAttrs.getValue("mutex_holder_trigger").jsonPrimitive.content)
        assertNull(unknownBgAttrs["mutex_holder_bg"])
        assertEquals(
            "duration_ms=400;inbox_rows_applied=0;inbox_rows_received=0;inbox_rows_not_applied_pages=0;synced_ok=1;mutex_wait_ms=300;mutex_holder_trigger=reconnect;snapshot_jitter_ms=0;pull_duration_ms=100;pages=1;first_sync=0;truncated=0",
            unknownBgAttrs.getValue("meta").jsonObject.getValue("outcomeDetail").jsonPrimitive.content,
        )

        // Sanitization applies to mutex_holder_trigger as well.
        val sanitizedHolderAttrs =
            ActivityForegroundSyncUpdated(
                serverId = "server-1",
                durationMillis = 300L,
                inboxRowsApplied = 0,
                syncedOk = true,
                timestampMillis = 1_700_006L,
                mutexWaitMillis = 250L,
                mutexHolderTrigger = "freshness;bad=1\n",
                mutexHolderBackgrounded = false,
            ).stateTransitionTraceAttrs()
        assertEquals("freshness_bad_1", sanitizedHolderAttrs.getValue("mutex_holder_trigger").jsonPrimitive.content)
        assertEquals("false", sanitizedHolderAttrs.getValue("mutex_holder_bg").jsonPrimitive.content)
        assertEquals(
            "duration_ms=300;inbox_rows_applied=0;inbox_rows_received=0;inbox_rows_not_applied_pages=0;synced_ok=1;mutex_wait_ms=250;mutex_holder_trigger=freshness_bad_1;mutex_holder_bg=0",
            sanitizedHolderAttrs.getValue("meta").jsonObject.getValue("outcomeDetail").jsonPrimitive.content,
        )

        // Failed pulls with known firstSync emit first_sync in both top-level attrs and outcomeDetail (#proj-mobile:#269).
        val failedFirstSyncAttrs =
            activityForegroundSyncUpdatedOf(
                serverId = "server-1",
                durationMillis = 5_100L,
                outcome =
                    RaftSyncPullOutcome(
                        result = RaftSyncPullResult.Failed(code = "snapshot_failed", cursorKept = false),
                        timing = RaftSyncPullTiming(mutexWaitMillis = 0L, snapshotJitterMillis = 0L, pullDurationMillis = 5_080L),
                        firstSync = true,
                    ),
                timestampMillis = 1_700_007L,
            ).stateTransitionTraceAttrs()
        assertEquals("failed", failedFirstSyncAttrs.getValue("key").jsonObject.getValue("outcome").jsonPrimitive.content)
        assertEquals("true", failedFirstSyncAttrs.getValue("first_sync").jsonPrimitive.content)
        assertEquals(
            "duration_ms=5100;inbox_rows_applied=0;inbox_rows_received=0;inbox_rows_not_applied_pages=0;synced_ok=0;failure_code=snapshot_failed;cursor_kept=0;mutex_wait_ms=0;snapshot_jitter_ms=0;pull_duration_ms=5080;first_sync=1",
            failedFirstSyncAttrs.getValue("meta").jsonObject.getValue("outcomeDetail").jsonPrimitive.content,
        )

        val failedIncrementalAttrs =
            activityForegroundSyncUpdatedOf(
                serverId = "server-1",
                durationMillis = 5_050L,
                outcome =
                    RaftSyncPullOutcome(
                        result = RaftSyncPullResult.Failed(code = "timeout", cursorKept = true),
                        timing = RaftSyncPullTiming(mutexWaitMillis = 0L, snapshotJitterMillis = 0L, pullDurationMillis = 5_020L),
                        firstSync = false,
                    ),
                timestampMillis = 1_700_008L,
            ).stateTransitionTraceAttrs()
        assertEquals("false", failedIncrementalAttrs.getValue("first_sync").jsonPrimitive.content)
        assertEquals(
            "duration_ms=5050;inbox_rows_applied=0;inbox_rows_received=0;inbox_rows_not_applied_pages=0;synced_ok=0;failure_code=timeout;cursor_kept=1;mutex_wait_ms=0;snapshot_jitter_ms=0;pull_duration_ms=5020;first_sync=0",
            failedIncrementalAttrs.getValue("meta").jsonObject.getValue("outcomeDetail").jsonPrimitive.content,
        )
    }

    @Test
    fun visibilityRefreshIsSkippedWhenSyncInboxRowsCoversFreshAllListButManualPullAndDownSocketStillRead() = runTest {
        val row = activityItem("ch-1", unreadCount = 1).copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")
        val inbox =
            RecordingInbox(
                listOf(
                    snapshot(listOf(row)),
                    snapshot(listOf(row.copy(latestActivitySeq = "11", unreadCount = 2))),
                    snapshot(listOf(row.copy(latestActivitySeq = "12", unreadCount = 3))),
                    snapshot(listOf(row.copy(latestActivitySeq = "13", unreadCount = 4))),
                )
            )
        var socketDownMs: Long? = null
        val logs = mutableListOf<String>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                nowMillis = { testScheduler.currentTime },
                diagnosticsLogger = { logs += it },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { true },
                socketDownForMillis = { socketDownMs },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(1, inbox.listReads.size)

        // Normal navigation return to Activity (active_edge -> Refresh) skips redundant full reload.
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1, inbox.listReads.size, "visibility Refresh skipped while sync_inbox_rows_v0 keeps All fresh")
        assertTrue(logs.any { "phase=skip reason=sync_inbox_rows_covered" in it }, logs.joinToString("\n"))

        // Manual pull always reads.
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(2, inbox.listReads.size, "manual PullRefresh still reads")

        // Explicit freshness catch-up (reconnect/gap) always reads.
        assertTrue(store.refreshForFreshness())
        assertEquals(3, inbox.listReads.size, "refreshForFreshness still reads")

        // Socket down -> visibility Refresh falls back to reading.
        socketDownMs = 5_000L
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(4, inbox.listReads.size, "visibility Refresh reads when socket is down")
    }

    private fun followedThreadInboxItem(
        threadId: String = "thread-56",
        parentMessageId: String = "parent-56",
        parentChannelId: String = "ch-parent",
        replyCount: Int = 55,
        unreadCount: Int = 55,
        hasMention: Boolean = true,
        latestActivitySeq: String = "200",
        latestActivityAt: String = "2026-11-24T09:50:00.000Z",
    ): InboxItem =
        InboxItem(
            key = "thread:$threadId",
            kind = InboxItemKind.Thread,
            channelId = ChannelId(threadId),
            channelName = "general",
            channelKind = ConversationKind.Channel,
            channelType = "channel",
            unreadCount = unreadCount,
            hasMention = hasMention,
            firstUnreadMessageId = if (unreadCount > 0) MessageId("r-1") else null,
            firstMentionMessageId = if (hasMention) MessageId("r-10") else null,
            threadChannelId = ChannelId(threadId),
            parentChannelId = ChannelId(parentChannelId),
            parentChannelName = "general",
            parentChannelKind = ConversationKind.Channel,
            parentChannelType = "channel",
            parentMessageId = MessageId(parentMessageId),
            parentMessagePreview = "Parent message text",
            parentMessageSenderId = "user-3",
            parentMessageSenderKind = MemberKind.Human,
            parentInHistory = true,
            latestActivityMessageId = MessageId("r-$replyCount"),
            latestActivityPreview = "reply $replyCount",
            latestActivityAt = latestActivityAt,
            latestActivitySenderName = "agent-1",
            latestActivitySenderId = "agent-1",
            latestActivitySenderKind = MemberKind.Agent,
            replyCount = replyCount,
            isFollowing = true,
            latestActivitySeq = latestActivitySeq,
            doneFrontierSeq = latestActivitySeq,
            doneFrontierSeqPresent = true,
            readStateLatestActivitySeq = latestActivitySeq,
        )

    @Test
    fun buildInsertedThreadRowRefusesUntrustedUnreadBaselineForNonOwnOrDelegatedReplies() {
        val untrusted = knownFollowed(threadId = "thread-56", replyCount = 55, unreadCount = 0, latestActivitySeq = "200")
            .copy(unreadBaselineConfirmed = false)
        val frame = threadUpdatedFrame(threadId = "thread-56", replyId = "r-56", seq = 201L, replyCount = 56, senderId = "user-2")
        val reply = message("r-56", channelId = "thread-56", authorId = "user-2", seq = 201L)

        val refused =
            buildInsertedThreadRow(
                event = frame,
                reply = reply,
                viewerId = "user-1",
                readOnArrival = false,
                followed = untrusted,
                parentChannel = knownParentChannel(),
            )
        assertEquals(ActivityThreadInsertResult.Refused("unread_baseline_untrusted"), refused)

        val refusedOnArrival =
            buildInsertedThreadRow(
                event = frame,
                reply = reply,
                viewerId = "user-1",
                readOnArrival = true,
                followed = untrusted,
                parentChannel = knownParentChannel(),
            )
        assertEquals(ActivityThreadInsertResult.Refused("unread_baseline_untrusted"), refusedOnArrival)

        // Delegated send on viewer's behalf does not read through on server, so still refused.
        val delegated =
            buildInsertedThreadRow(
                event = frame.copy(latestReply = frame.latestReply!!.copy(senderId = "user-1")),
                reply =
                    reply.copy(
                        author = reply.author.copy(id = MemberId("user-1"), kind = MemberKind.Human),
                        delegatedBy = MessageDelegatedBy(id = "agent-1", name = "Agent One"),
                    ),
                viewerId = "user-1",
                readOnArrival = false,
                followed = untrusted,
                parentChannel = knownParentChannel(),
            )
        assertEquals(ActivityThreadInsertResult.Refused("unread_baseline_untrusted"), delegated)

        // Viewer's own reply with countsUnread=false does NOT read through on server, so still refused.
        val silentOwn =
            buildInsertedThreadRow(
                event = frame.copy(latestReply = frame.latestReply!!.copy(senderId = "user-1"), latestReplyCountsUnread = false),
                reply = message("r-56", channelId = "thread-56", authorId = "user-1", seq = 201L).copy(countsUnread = false),
                viewerId = "user-1",
                readOnArrival = false,
                followed = untrusted,
                parentChannel = knownParentChannel(),
            )
        assertEquals(ActivityThreadInsertResult.Refused("unread_baseline_untrusted"), silentOwn)

        // Viewer's own direct reply reads through on server, so unread=0 is exact even with untrusted baseline.
        val ownFrame = threadUpdatedFrame(threadId = "thread-56", replyId = "r-56", seq = 201L, replyCount = 56, senderId = "user-1")
        val ownReply = message("r-56", channelId = "thread-56", authorId = "user-1", seq = 201L)
        val insertedOwn =
            buildInsertedThreadRow(
                event = ownFrame,
                reply = ownReply,
                viewerId = "user-1",
                readOnArrival = false,
                followed = untrusted,
                parentChannel = knownParentChannel(),
            )
        val inserted = assertIs<ActivityThreadInsertResult.Inserted>(insertedOwn)
        assertEquals(0, inserted.row.unreadCount)
    }

    @Test
    fun doneFollowedThreadWith55UnreadDoesNotGuessOneAndFetchesRealCountViaSyncInboxRows() = runTest {
        // #raft-architecture:#67 (Tenny 033d9f4b item 4, AndyLok 1/56 row): marking a followed thread
        // Done used to cache unreadCount=0 in knownFollowedThreads; after Done hold expired, the next
        // reply blindly inserted unread=1 instead of fetching the real server count (56 + mention).
        val existingRow =
            activityItem("ch-1", unreadCount = 0).copy(
                latestActivitySeq = "10",
                readStateLatestActivitySeq = "10",
                lastMessageAt = "2026-11-24T09:00:00.000Z",
            )
        val thread56 = followedThreadInboxItem()
        val inbox =
            RecordingInbox(
                listOf(
                    snapshot(listOf(thread56, existingRow)),
                    snapshot(listOf(existingRow)),
                )
            )
        val syncHints = mutableListOf<Pair<String, String>>()
        val checks = mutableListOf<ActivityInPlaceCheck>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { true },
                onSyncPullHint = { serverId, reason -> syncHints += serverId to reason },
                inPlaceCheckSink = { _, check -> checks += check },
                knownThreadContext = { _, _, _, _ ->
                    // Production RaftSharedStoreProvider never populates external.followed (only parentChannel/follow).
                    ActivityUnlistedThreadContext(
                        follow = ActivityKnownThreadFollow.Followed,
                        parentChannel = knownParentChannel(),
                    )
                },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.MarkDone(thread56))
        runCurrent()
        assertEquals(listOf("channel:ch-1"), store.state.value.items.map { it.key })

        // Advance past the 90s Done hold TTL so knownFollowedThreads is the only local cache left.
        advanceTimeBy(ActivityLocalMutationHoldMillis + 5_000L)
        runCurrent()
        val listReadsBeforeReply = inbox.listReads.size

        // Reply #56 arrives: must NOT insert a guessed unread=1 row; requests sync_inbox_rows instead.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                threadUpdatedFrame(
                    threadId = "thread-56",
                    parentMessageId = "parent-56",
                    replyId = "r-56",
                    seq = 201L,
                    replyCount = 56,
                    senderId = "agent-1",
                    senderType = "agent",
                )
            )
        )
        runCurrent()

        assertEquals(listOf("channel:ch-1"), store.state.value.items.map { it.key }, "must never display guessed unread=1")
        assertEquals(listOf("server-1" to "thread_reply_absent"), syncHints)
        assertEquals(listReadsBeforeReply, inbox.listReads.size, "no full inbox reload on reply when sync_inbox_rows_v0 is on")

        // Server sync upsert delivers real unread=56 and hasMention=true.
        val syncRow =
            """{"kind":"thread","threadChannelId":"thread-56","parentMessageId":"parent-56",""" +
                """"parentChannelId":"ch-parent","parentChannelName":"general","parentChannelType":"channel",""" +
                """"parentMessagePreview":"Parent message text","latestActivityMessageId":"r-56",""" +
                """"latestActivityPreview":"reply r-56","latestActivityAt":"2026-11-24T10:00:00.000Z",""" +
                """"latestActivitySeq":"201","replyCount":56,"unreadCount":56,"hasMention":true,"isFollowing":true}"""
        store.applySyncInboxRows("server-1", syncChanges(syncInboxRowUpsert(9, "thread-56", syncRow)))

        val listed = store.state.value.items.first { it.key == "thread:thread-56" }
        assertEquals(56, listed.unreadCount)
        assertTrue(listed.hasMention)
        val check = checks.single()
        assertEquals("appeared", check.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, check.outcome)
    }

    @Test
    fun doneFollowedThreadWith55UnreadFetchesSingleRowByIdsWhenSyncInboxRowsOff() = runTest {
        val existingRow =
            activityItem("ch-1", unreadCount = 0).copy(
                latestActivitySeq = "10",
                readStateLatestActivitySeq = "10",
                lastMessageAt = "2026-11-24T09:00:00.000Z",
            )
        val thread56Before = followedThreadInboxItem()
        val thread56ServerAfter =
            followedThreadInboxItem(
                replyCount = 56,
                unreadCount = 56,
                hasMention = true,
                latestActivitySeq = "201",
                latestActivityAt = "2026-11-24T10:00:00.000Z",
            )
        val inbox =
            RecordingInbox(
                // 1) Initial load with thread-56 (55 unread, hasMention=true)
                // 2) Lagging post-Done refresh still carrying thread-56 (hidden by doneOverlay; must NOT re-confirm baseline!)
                // 3) Settled refresh once Done reaches the server (retires doneOverlay while knownFollowedThreads stays unconfirmed)
                lists =
                    listOf(
                        snapshot(listOf(thread56Before, existingRow)),
                        snapshot(listOf(thread56Before, existingRow)),
                        snapshot(listOf(existingRow)),
                    ),
                rowAnswers = mapOf("thread-56" to thread56ServerAfter),
            )
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { false },
                knownThreadContext = { _, _, _, _ ->
                    ActivityUnlistedThreadContext(
                        follow = ActivityKnownThreadFollow.Followed,
                        parentChannel = knownParentChannel(),
                    )
                },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        // Mark Done triggers lagging refresh #2 (hidden by doneOverlay); then settled refresh #3 and TTL expiry.
        store.dispatch(SharedActivityIntent.MarkDone(thread56Before))
        runCurrent()
        assertEquals(listOf("channel:ch-1"), store.state.value.items.map { it.key })
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf("channel:ch-1"), store.state.value.items.map { it.key })
        advanceTimeBy(ActivityLocalMutationHoldMillis + 5_000L)
        runCurrent()
        val listReadsBeforeReply = inbox.listReads.size

        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                threadUpdatedFrame(
                    threadId = "thread-56",
                    parentMessageId = "parent-56",
                    replyId = "r-56",
                    seq = 201L,
                    replyCount = 56,
                    senderId = "agent-1",
                    senderType = "agent",
                )
            )
        )
        runCurrent()

        assertEquals(listOf("channel:ch-1"), store.state.value.items.map { it.key }, "no guessed unread=1 before ?ids= answer")
        advanceTimeBy(ActivityRowRereadDelayMillis + 500L)
        runCurrent()

        assertEquals(listOf(listOf("thread-56")), inbox.rowReads, "fetches single row via ?ids=")
        assertEquals(listReadsBeforeReply, inbox.listReads.size, "no full list reload needed on reply")
        val listed = store.state.value.items.first { it.key == "thread:thread-56" }
        assertEquals(56, listed.unreadCount)
        assertTrue(listed.hasMention)
    }

    @Test
    fun syncRowDeleteInvalidatesCachedFollowedThreadBaselineSoLaterReplyFetchesServerCount() = runTest {
        val existingRow =
            activityItem("ch-1", unreadCount = 0).copy(
                latestActivitySeq = "10",
                readStateLatestActivitySeq = "10",
                lastMessageAt = "2026-11-24T09:00:00.000Z",
            )
        val threadInitiallyZero = followedThreadInboxItem(replyCount = 55, unreadCount = 0, hasMention = false)
        val inbox = RecordingInbox(listOf(snapshot(listOf(threadInitiallyZero, existingRow))))
        val syncHints = mutableListOf<Pair<String, String>>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { true },
                onSyncPullHint = { serverId, reason -> syncHints += serverId to reason },
                knownThreadContext = { _, _, _, _ ->
                    ActivityUnlistedThreadContext(
                        follow = ActivityKnownThreadFollow.Followed,
                        parentChannel = knownParentChannel(),
                    )
                },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        // Remote Done arrives via sync_inbox_rows delete, then Done hold expires.
        store.applySyncInboxRows("server-1", syncChanges(syncInboxRowDelete(1, "thread-56", position = "200", reason = "done")))
        runCurrent()
        assertEquals(listOf("channel:ch-1"), store.state.value.items.map { it.key })
        advanceTimeBy(ActivityLocalMutationHoldMillis + 5_000L)
        runCurrent()

        // New reply arrives: cached baseline was invalidated on InboxRowDelete, so no blind 0+1=1 insert.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                threadUpdatedFrame(
                    threadId = "thread-56",
                    parentMessageId = "parent-56",
                    replyId = "r-56",
                    seq = 201L,
                    replyCount = 56,
                )
            )
        )
        runCurrent()

        assertEquals(listOf("channel:ch-1"), store.state.value.items.map { it.key })
        assertEquals(listOf("server-1" to "thread_reply_absent"), syncHints)
    }

    @Test
    fun markAllReadAndDurableReadStateV1InvalidateCachedFollowedThreadBaselines() = runTest {
        // Reproduces P1-5:
        // 1) markAllRead() invalidates cached knownFollowedThreads baselines so an unlisted thread cached with
        //    unreadCount=55 does not blindly insert unread=56 after markAllRead zeroed it on the server.
        // 2) applyReadStateV1Projection() invalidates cached baseline for the updated thread channel.
        val existingRow =
            activityItem("ch-1", unreadCount = 1).copy(
                latestActivitySeq = "10",
                readStateLatestActivitySeq = "10",
                lastMessageAt = "2026-11-24T09:00:00.000Z",
            )
        val thread55 = followedThreadInboxItem(replyCount = 55, unreadCount = 55, hasMention = false)
        val inbox =
            RecordingInbox(
                listOf(
                    snapshot(listOf(thread55, existingRow)),
                    // Thread paged off / no longer in page 1 after refresh.
                    snapshot(listOf(existingRow)),
                )
            )
        val syncHints = mutableListOf<Pair<String, String>>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptOwnerFactory = { serverId, accountId ->
                    ReadReceiptOwner(environmentId = "test-env", accountId = accountId, serverId = serverId)
                },
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { true },
                onSyncPullHint = { serverId, reason -> syncHints += serverId to reason },
                knownThreadContext = { _, _, _, _ ->
                    ActivityUnlistedThreadContext(
                        follow = ActivityKnownThreadFollow.Followed,
                        parentChannel = knownParentChannel(),
                    )
                },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        // Move thread-56 off the visible page while keeping its cached entry in knownFollowedThreads.
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf("channel:ch-1"), store.state.value.items.map { it.key })

        // Mark all read -> invalidates all cached knownFollowedThreads baselines.
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()

        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                threadUpdatedFrame(
                    threadId = "thread-56",
                    parentMessageId = "parent-56",
                    replyId = "r-56",
                    seq = 201L,
                    replyCount = 56,
                )
            )
        )
        runCurrent()
        assertEquals(listOf("channel:ch-1"), store.state.value.items.map { it.key }, "must not insert stale 55+1=56 after markAllRead")
        assertEquals(listOf("server-1" to "thread_reply_absent"), syncHints)

        // Now verify durable ReadStateV1 projection invalidates cached baseline too.
        val v1Row = followedThreadInboxItem(threadId = "thread-v1", parentMessageId = "parent-v1", replyCount = 10, unreadCount = 0, hasMention = false)
        val v1Inbox =
            RecordingInbox(
                listOf(
                    snapshot(listOf(v1Row, existingRow)),
                    snapshot(listOf(existingRow)),
                )
            )
        val v1SyncHints = mutableListOf<Pair<String, String>>()
        val v1Store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = v1Inbox,
                readReceiptOwnerFactory = { serverId, accountId ->
                    ReadReceiptOwner(environmentId = "test-env", accountId = accountId, serverId = serverId)
                },
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { true },
                onSyncPullHint = { serverId, reason -> v1SyncHints += serverId to reason },
                knownThreadContext = { _, _, _, _ ->
                    ActivityUnlistedThreadContext(
                        follow = ActivityKnownThreadFollow.Followed,
                        parentChannel = knownParentChannel(),
                    )
                },
            )
        v1Store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        v1Store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        v1Store.applyReadStateV1Projection(
            ReadStateV1ProductionOwner(environmentId = "test-env", accountId = "user-1", serverId = "server-1"),
            ReadStateV1Fact(
                channelId = "thread-v1",
                maxReadSeq = 5L,
                readStateVersion = 2L,
            ),
        )
        runCurrent()

        v1Store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                threadUpdatedFrame(
                    threadId = "thread-v1",
                    parentMessageId = "parent-v1",
                    replyId = "r-11",
                    seq = 201L,
                    replyCount = 11,
                )
            )
        )
        runCurrent()
        assertEquals(listOf("channel:ch-1"), v1Store.state.value.items.map { it.key }, "must not blindly insert after ReadStateV1 update")
        assertEquals(listOf("server-1" to "thread_reply_absent"), v1SyncHints)
    }

    @Test
    fun hiddenSummaryTabUnlistedThreadWithUntrustedBaselineFetchesSingleRowByIdsWhenSyncOff() = runTest {
        val existingRow =
            activityItem("ch-1", unreadCount = 0).copy(
                latestActivitySeq = "10",
                readStateLatestActivitySeq = "10",
                lastMessageAt = "2026-11-24T09:00:00.000Z",
            )
        val thread56Before = followedThreadInboxItem()
        val thread56ServerAfter =
            followedThreadInboxItem(
                replyCount = 56,
                unreadCount = 56,
                hasMention = true,
                latestActivitySeq = "201",
                latestActivityAt = "2026-11-24T10:00:00.000Z",
            )
        val inbox =
            RecordingInbox(
                lists = listOf(snapshot(listOf(thread56Before, existingRow)), snapshot(listOf(existingRow))),
                rowAnswers = mapOf("thread-56" to thread56ServerAfter),
            )
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { false },
                knownThreadContext = { _, _, _, _ ->
                    ActivityUnlistedThreadContext(
                        follow = ActivityKnownThreadFollow.Followed,
                        parentChannel = knownParentChannel(),
                    )
                },
            )
        store.dispatch(SharedActivityIntent.SurfaceActive(false))
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.MarkDone(thread56Before))
        runCurrent()
        advanceTimeBy(ActivityLocalMutationHoldMillis + 5_000L)
        runCurrent()
        val listReadsBeforeReply = inbox.listReads.size

        store.dispatch(
            SharedActivityIntent.ApplyRealtimeSummaryEvent(
                event =
                    threadUpdatedFrame(
                        threadId = "thread-56",
                        parentMessageId = "parent-56",
                        replyId = "r-56",
                        seq = 201L,
                        replyCount = 56,
                    ),
                activeConversationId = null,
                primarySurfaceVisible = true,
            )
        )
        runCurrent()
        assertEquals(listOf("channel:ch-1"), store.state.value.items.map { it.key }, "no guessed 1 on hidden tab")

        advanceTimeBy(ActivityRowRereadDelayMillis + 500L)
        runCurrent()
        assertEquals(listOf(listOf("thread-56")), inbox.rowReads, "hidden tab fetches single row via ?ids=")
        assertEquals(listReadsBeforeReply, inbox.listReads.size, "no full list reload")
        assertEquals(56, store.state.value.items.first { it.key == "thread:thread-56" }.unreadCount)
    }
}
