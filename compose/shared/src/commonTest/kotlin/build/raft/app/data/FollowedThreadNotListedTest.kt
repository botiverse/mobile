package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageConversationContext
import build.raft.app.model.MessageId
import build.raft.app.model.MessageMention
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageType
import build.raft.app.model.NotificationLevelChanged
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import build.raft.app.network.sync.SyncCoreViewerStateWrite
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Web parity tests for `#wg-mobile-sync:#533` (`botiverse/slock` `#19098`, `#19099`, `#19108`):
 * - `HomeCoalescedRefresh.requestNow()` skipping double waits while folding queued asks & deferring while hidden.
 * - `InboxParser` decoding `followed` (`true` / `false` / omitted) on `GET /channels/:id/threads`.
 * - `FollowedNotListedCoordinator` gating reloads, batching `followed_not_listed_ask` summary reads
 *   with `X-Raft-Fetch-Trigger`, `followedWhenQueued` race guard, burst/chunk/concurrency caps.
 * - `RememberedFollowedThreads` session memory across read-drop cycles (skipping stale seeds) until
 *   unfollowed or `NotificationLevelChanged`.
 * - `SharedHomeStore` & `SharedFollowedTaskUnreadStore` end-to-end integration.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FollowedThreadNotListedTest {
    private val serverId = ServerId("srv-1")
    private val viewerId = "user-me"
    private val otherUserId = "user-other"
    private val me =
        MemberProfile(
            id = MemberId(viewerId),
            displayName = "Me",
            handle = "me",
            kind = MemberKind.Human,
            presence = Presence.Active,
        )
    private val other =
        MemberProfile(
            id = MemberId(otherUserId),
            displayName = "Other",
            handle = "other",
            kind = MemberKind.Human,
            presence = Presence.Active,
        )

    @Test
    fun homeCoalescedRefreshRequestNowRunsImmediatelyCancelsPendingTimerFoldsAsksAndDefersWhileHidden() = runTest {
        val runs = mutableListOf<Int>()
        var visible = true
        val refresh =
            HomeCoalescedRefresh.withCoalescedCount(
                scope = backgroundScope,
                delayMillis = 1_500L,
                isVisible = { visible },
            ) { coalesced ->
                runs += coalesced
            }

        refresh.request()
        refresh.request()
        runCurrent()
        assertEquals(emptyList(), runs, "requests wait for the coalesce window")

        refresh.requestNow()
        runCurrent()
        assertEquals(listOf(3), runs, "requestNow runs immediately and folds pending requests")

        // Pending timer was cancelled: advancing past 1500ms does not fire a duplicate run.
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(listOf(3), runs)

        // While hidden, requestNow still defers until visibility returns.
        visible = false
        refresh.requestNow()
        runCurrent()
        assertEquals(listOf(3), runs, "hidden surface defers requestNow")

        visible = true
        refresh.flushIfPending()
        runCurrent()
        assertEquals(listOf(3), runs, "flushIfPending schedules one coalesce window")
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(listOf(3, 1), runs)
    }

    @Test
    fun parseChannelThreadSummaryRecordDecodesServedFollowedBooleanAndFetchHelperSendsTriggerHeaders() = runTest {
        val body =
            """
            {
              "parent-1": { "threadChannelId": "thread-1", "replyCount": 2, "unreadCount": 1, "followed": true },
              "parent-2": { "threadChannelId": "thread-2", "replyCount": 4, "unreadCount": 0, "followed": false },
              "parent-3": { "threadChannelId": "thread-3", "replyCount": 1, "unreadCount": 0 }
            }
            """.trimIndent()
        val parsed = assertNotNull(parseChannelThreadSummaryRecord(body))
        val byParent = parsed.items.associateBy { it.parentMessageId?.value }
        assertEquals(true, byParent["parent-1"]?.isFollowing)
        assertEquals(false, byParent["parent-2"]?.isFollowing)
        assertNull(byParent["parent-3"]?.isFollowing)

        val recordedHeaders = mutableListOf<Map<String, String>>()
        val recordedQueries = mutableListOf<List<Pair<String, String>>>()
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse =
                    requestWithHeaders(priority, path, emptyMap(), method, query, serverIdOverride, bodyText)

                override suspend fun requestWithHeaders(
                    priority: DataRequestPriority,
                    path: String,
                    headers: Map<String, String>,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    assertEquals("channels/ch-1/threads", path)
                    assertEquals(serverId, serverIdOverride)
                    recordedHeaders += headers
                    recordedQueries += query
                    return HomeNetworkResponse(200, body)
                }
            }

        val fetched =
            withInboxFetchReason(
                InboxFetchReason.RealtimeFallback,
                InboxRefreshTriggerCount(InboxRefreshTrigger.FollowedNotListedAsk, coalesced = 3),
            ) {
                fetchChannelThreadFollowedStates(
                    networkClient = network,
                    serverId = serverId,
                    parentChannelId = ChannelId("ch-1"),
                    parentMessageIds = listOf(MessageId("parent-1"), MessageId("parent-2"), MessageId("parent-3")),
                )
            }
        assertEquals(mapOf("parent-1" to true, "parent-2" to false, "parent-3" to null), fetched)
        assertEquals(listOf(listOf("parentMessageIds" to "parent-1,parent-2,parent-3")), recordedQueries)
        assertEquals(
            listOf(
                mapOf(
                    RaftFetchReasonHeader to "realtime_fallback",
                    RaftFetchTriggerHeader to "followed_not_listed_ask",
                    RaftFetchCoalescedHeader to "3",
                )
            ),
            recordedHeaders,
        )

        // Unlabelled call sends no fetch-reason or trigger headers.
        fetchChannelThreadFollowedStates(
            networkClient = network,
            serverId = serverId,
            parentChannelId = ChannelId("ch-1"),
            parentMessageIds = listOf(MessageId("parent-1")),
        )
        assertEquals(emptyMap(), recordedHeaders.last())
    }

    @Test
    fun repliesIntoUnknownThreadsBatchOneSummaryAskAndSkipListReloadWhenNotFollowed() = runTest {
        val summaryReads = mutableListOf<Triple<String, List<String>, Map<String, String>>>()
        var reloadRequests = 0
        var reloadNowRequests = 0
        val coordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, channelId, parentIds ->
                    summaryReads += Triple(channelId.value, parentIds.map { it.value }, currentInboxFetchReasonHeaders())
                    parentIds.associate { it.value to false }
                },
                reloadRequest = { reloadRequests += 1 },
                reloadRequestNow = { reloadNowRequests += 1 },
                nextAskDelayMillis = { 2_000L },
            )

        for (n in 1..5) {
            assertEquals(
                FollowedMissDecision.Ask,
                coordinator.onUnlistedThreadReply(
                    miss = unlistedMiss(n),
                    viewerId = viewerId,
                    currentlyListed = false,
                    parentMessage = null,
                ),
            )
        }
        advanceTimeBy(2_000L)
        runCurrent()

        assertEquals(1, summaryReads.size, "all 5 threads in same channel share one summary ask")
        assertEquals(listOf("parent-1", "parent-2", "parent-3", "parent-4", "parent-5"), summaryReads.single().second)
        assertEquals("followed_not_listed_ask", summaryReads.single().third[RaftFetchTriggerHeader])
        assertEquals("5", summaryReads.single().third[RaftFetchCoalescedHeader])
        assertEquals(0, reloadRequests)
        assertEquals(0, reloadNowRequests)
        assertEquals(false, coordinator.servedFollowedForTest("parent-3"))

        // Later replies into those answered threads issue zero reads.
        for (i in 1..5) {
            assertEquals(
                FollowedMissDecision.NotFollowed,
                coordinator.onUnlistedThreadReply(
                    miss = unlistedMiss(1, replyId = "reply-later-$i"),
                    viewerId = viewerId,
                    currentlyListed = false,
                    parentMessage = null,
                ),
            )
        }
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1, summaryReads.size, "no second summary ask for answered-not-followed thread")
        assertEquals(0, reloadRequests)
        assertEquals(0, reloadNowRequests)
    }

    @Test
    fun lateNotFollowedAnswerDoesNotOverwriteNewerOwnReplyOrPrefsChange() = runTest {
        val gate = CompletableDeferred<Unit>()
        var summaryCalls = 0
        val coordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, _, parentIds ->
                    summaryCalls += 1
                    gate.await()
                    parentIds.associate { it.value to false }
                },
                reloadRequest = {},
                nextAskDelayMillis = { 1_500L },
            )

        // Start in-flight summary ask for parent-1 and parent-2.
        coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null)
        coordinator.onUnlistedThreadReply(unlistedMiss(2), viewerId, currentlyListed = false, parentMessage = null)
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(1, summaryCalls, "summary read is in flight")

        // Own reply into thread-1 arrives while read is in flight -> sets followed = true.
        assertEquals(
            FollowedMissDecision.NotUnread,
            coordinator.onUnlistedThreadReply(
                miss = unlistedMiss(1, sender = me, isUnread = false),
                viewerId = viewerId,
                currentlyListed = false,
                parentMessage = null,
            ),
        )
        assertEquals(true, coordinator.servedFollowedForTest("parent-1"))

        // Remote notification_prefs:updated arrives for thread-2 while read is in flight.
        coordinator.noteThreadFollowChanged(serverId.value, "thread-2")

        // Release the late `followed: false` answer.
        gate.complete(Unit)
        runCurrent()

        assertEquals(true, coordinator.servedFollowedForTest("parent-1"), "late false must not overwrite newer own-reply follow")
        assertNull(coordinator.servedFollowedForTest("parent-2"), "late false must not land after prefs change")
        assertEquals(
            ActivityKnownThreadFollow.Followed,
            coordinator.knownThreadFollow("parent-1", "thread-1", currentlyListed = false),
        )
        assertEquals(
            ActivityKnownThreadFollow.Unknown,
            coordinator.knownThreadFollow("parent-2", "thread-2", currentlyListed = false),
        )
    }

    @Test
    fun namedThreadPrefsChangeDoesNotDropUnrelatedInFlightFollowedAnswer() = runTest {
        val gate = CompletableDeferred<Unit>()
        var reloadNowCalls = 0
        val coordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, _, _ ->
                    gate.await()
                    mapOf("parent-1" to true, "parent-2" to false)
                },
                reloadRequest = {},
                reloadRequestNow = { reloadNowCalls += 1 },
                nextAskDelayMillis = { 1_500L },
            )

        coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null)
        coordinator.onUnlistedThreadReply(unlistedMiss(2), viewerId, currentlyListed = false, parentMessage = null)
        advanceTimeBy(1_500L)
        runCurrent()

        // An unrelated thread (whose parent is unknown here) receives notification_prefs:updated.
        coordinator.noteThreadFollowChanged(serverId.value, "thread-unrelated-99")
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, reloadNowCalls, "unrelated thread prefs change must not drop in-flight followed=true answer")
        assertEquals(true, coordinator.servedFollowedForTest("parent-1"))
        assertEquals(false, coordinator.servedFollowedForTest("parent-2"))
    }

    @Test
    fun inFlightMentionSystemAndJointRepliesReloadImmediatelyEvenWhenFollowIsUnknown() = runTest {
        val gate = CompletableDeferred<Unit>()
        var summaryCalls = 0
        var reloadRequests = 0
        val coordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, _, parentIds ->
                    summaryCalls += 1
                    gate.await()
                    parentIds.associate { it.value to false }
                },
                reloadRequest = { reloadRequests += 1 },
                reloadRequestNow = { reloadRequests += 1 },
                nextAskDelayMillis = { 1_500L },
            )

        // Reply 1 (plain, follow=Unknown) starts an in-flight summary ask.
        assertEquals(
            FollowedMissDecision.Ask,
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null),
        )
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(1, summaryCalls)

        // Reply 2 mentions the viewer while Reply 1's summary read is still in flight -> must Reload directly!
        assertEquals(
            FollowedMissDecision.Reload,
            coordinator.onUnlistedThreadReply(
                unlistedMiss(1, replyId = "reply-mention", mentions = listOf(MessageMention(type = "user", id = viewerId, name = "me"))),
                viewerId,
                currentlyListed = false,
                parentMessage = null,
            ),
        )
        assertEquals(1, reloadRequests, "mention during in-flight ask reloads directly without getting lost")

        // System reply and joint-parent reply with follow=Unknown also Reload directly (0 extra summary asks).
        val systemMiss =
            unlistedMiss(2).let { base ->
                base.copy(latestReply = base.latestReply?.copy(messageType = MessageType.System))
            }
        assertEquals(
            FollowedMissDecision.Reload,
            coordinator.onUnlistedThreadReply(systemMiss, viewerId, currentlyListed = false, parentMessage = null),
        )
        assertEquals(
            FollowedMissDecision.Reload,
            coordinator.onUnlistedThreadReply(
                unlistedMiss(3).copy(parentChannelType = "joint"),
                viewerId,
                currentlyListed = false,
                parentMessage = null,
            ),
        )
        assertEquals(3, reloadRequests)

        gate.complete(Unit)
        runCurrent()
        assertNull(coordinator.servedFollowedForTest("parent-1"), "stale false answer dropped after in-flight mention")
    }

    @Test
    fun summaryConfirmingFollowedReloadsImmediatelyWithoutStackingSecondWait() = runTest {
        val listReloads = mutableListOf<Int>()
        val refresh =
            HomeCoalescedRefresh.withCoalescedCount(scope = backgroundScope, delayMillis = 1_500L) { coalesced ->
                listReloads += coalesced
            }
        var summaryCalls = 0
        val coordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, _, _ ->
                    summaryCalls += 1
                    mapOf("parent-1" to true)
                },
                reloadRequest = { refresh.request() },
                reloadRequestNow = { refresh.requestNow() },
                nextAskDelayMillis = { 2_500L },
            )

        coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null)
        // Advance ONLY the summary ask window (2500ms), NOT an additional 1500ms.
        advanceTimeBy(2_500L)
        runCurrent()

        assertEquals(1, summaryCalls)
        assertEquals(listOf(1), listReloads, "reloads immediately via requestNow without a second 1.5s wait")
        assertTrue(coordinator.isRememberedForTest("parent-1", "thread-1"))
    }

    @Test
    fun olderServerOmittingFollowedAndFailedSummaryReadFailOpenToImmediateListReload() = runTest {
        for (response in listOf<Map<String, Boolean?>?>(mapOf("parent-1" to null), null)) {
            var reloadNow = 0
            val coordinator =
                FollowedNotListedCoordinator(
                    scope = backgroundScope,
                    currentServerId = { serverId.value },
                    summaryFetcher = { _, _, _ -> response },
                    reloadRequest = {},
                    reloadRequestNow = { reloadNow += 1 },
                    nextAskDelayMillis = { 1_500L },
                )
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null)
            advanceTimeBy(1_500L)
            runCurrent()
            assertEquals(1, reloadNow, "fails open to reload when summary omits followed or errors")
        }
    }

    @Test
    fun knownNotFollowedWithLoadedNonAuthoredParentSkipsUntilMentionOrOwnReplyOrPrefsChange() = runTest {
        var summaryCalls = 0
        var reloadRequests = 0
        var reloadNowRequests = 0
        var answerFollowed = true
        val coordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, _, parentIds ->
                    summaryCalls += 1
                    parentIds.associate { it.value to answerFollowed }
                },
                reloadRequest = { reloadRequests += 1 },
                reloadRequestNow = { reloadNowRequests += 1 },
                nextAskDelayMillis = { 1_500L },
            )
        val otherParent = ActivityKnownParentMessage(senderId = otherUserId, senderKind = MemberKind.Human)
        coordinator.noteServedSummary("parent-1", "thread-1", followed = false)

        // Plain reply from another user on a non-authored parent -> NotFollowed, 0 reads.
        assertEquals(
            FollowedMissDecision.NotFollowed,
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = otherParent),
        )
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, summaryCalls)
        assertEquals(0, reloadRequests)

        // Reply mentioning viewer -> Reload, and clears stale served `false` so next reply asks.
        assertEquals(
            FollowedMissDecision.Reload,
            coordinator.onUnlistedThreadReply(
                unlistedMiss(1, mentions = listOf(MessageMention(type = "user", id = viewerId, name = "me"))),
                viewerId,
                currentlyListed = false,
                parentMessage = otherParent,
            ),
        )
        assertEquals(1, reloadRequests)
        assertNull(coordinator.servedFollowedForTest("parent-1"))

        // Next reply now asks because mention cleared stale `false`.
        assertEquals(
            FollowedMissDecision.Ask,
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = otherParent),
        )
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(1, summaryCalls)
        assertEquals(1, reloadNowRequests)

        // Reset back to served false, then own reply -> sets followed = true so next reply reloads directly.
        coordinator.noteServedSummary("parent-2", "thread-2", followed = false)
        assertEquals(
            FollowedMissDecision.NotUnread,
            coordinator.onUnlistedThreadReply(unlistedMiss(2, sender = me, isUnread = false), viewerId, false, otherParent),
        )
        assertEquals(true, coordinator.servedFollowedForTest("parent-2"))
        assertEquals(
            FollowedMissDecision.Reload,
            coordinator.onUnlistedThreadReply(unlistedMiss(2), viewerId, false, otherParent),
        )
        assertEquals(2, reloadRequests)
        assertEquals(1, summaryCalls, "own reply promoted follow without asking summary")

        // Reset back to served false, then notification_prefs:updated -> forgets served false, next reply asks.
        coordinator.noteServedSummary("parent-3", "thread-3", followed = false)
        coordinator.noteThreadFollowChanged(serverId.value, "thread-3")
        assertNull(coordinator.servedFollowedForTest("parent-3"))
        answerFollowed = true
        assertEquals(
            FollowedMissDecision.Ask,
            coordinator.onUnlistedThreadReply(unlistedMiss(3), viewerId, false, otherParent),
        )
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(2, summaryCalls)
        assertEquals(2, reloadNowRequests)
    }

    @Test
    fun burstOverFiveChannelsFallsBackToSingleImmediateReloadAndUpToFiveCapsConcurrencyAtTwo() = runTest {
        var summaryCalls = 0
        var reloadNowCalls = 0
        val burstCoordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, _, _ ->
                    summaryCalls += 1
                    emptyMap()
                },
                reloadRequest = {},
                reloadRequestNow = { reloadNowCalls += 1 },
                nextAskDelayMillis = { 1_500L },
            )
        for (i in 1..6) {
            burstCoordinator.onUnlistedThreadReply(
                miss = unlistedMiss(i, parentChannelId = "ch-burst-$i"),
                viewerId = viewerId,
                currentlyListed = false,
                parentMessage = null,
            )
        }
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(0, summaryCalls, "burst > 5 channels skips per-channel summary reads")
        assertEquals(1, reloadNowCalls, "burst falls back to one immediate list reload")

        // Up to 5 channels run with concurrency <= 2 and deduplicate in-flight parent ids.
        val gate = CompletableDeferred<Unit>()
        var inFlight = 0
        var maxInFlight = 0
        var completed = 0
        var started = 0
        val cappedCoordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, _, parentIds ->
                    started += 1
                    inFlight += 1
                    if (inFlight > maxInFlight) maxInFlight = inFlight
                    gate.await()
                    inFlight -= 1
                    completed += 1
                    parentIds.associate { it.value to false }
                },
                reloadRequest = {},
                reloadRequestNow = {},
                nextAskDelayMillis = { 1_500L },
            )
        for (i in 1..5) {
            cappedCoordinator.onUnlistedThreadReply(
                miss = unlistedMiss(i, parentChannelId = "ch-cap-$i"),
                viewerId = viewerId,
                currentlyListed = false,
                parentMessage = null,
            )
        }
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(2, started, "at most 2 channel summary reads in flight at once")

        // Duplicate reply for an already in-flight thread is not re-queued.
        cappedCoordinator.onUnlistedThreadReply(
            miss = unlistedMiss(1, parentChannelId = "ch-cap-1"),
            viewerId = viewerId,
            currentlyListed = false,
            parentMessage = null,
        )
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(2, started)

        gate.complete(Unit)
        runCurrent()
        assertEquals(5, completed)
        assertEquals(2, maxInFlight)
    }

    @Test
    fun moreThreadIdsThanOneAddressHoldsAreChunked() = runTest {
        val chunkSizes = mutableListOf<Int>()
        val coordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, _, parentIds ->
                    chunkSizes += parentIds.size
                    parentIds.associate { it.value to false }
                },
                reloadRequest = {},
                reloadRequestNow = {},
                nextAskDelayMillis = { 1_500L },
            )
        for (i in 1..(FOLLOWED_SUMMARY_ASK_IDS_MAX + 1)) {
            coordinator.onUnlistedThreadReply(
                miss = unlistedMiss(i, parentChannelId = "ch-1"),
                viewerId = viewerId,
                currentlyListed = false,
                parentMessage = null,
            )
        }
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(listOf(FOLLOWED_SUMMARY_ASK_IDS_MAX, 1), chunkSizes)
    }

    @Test
    fun rememberedFollowedThreadSkipsStaleSeedsReloadsDirectlyAfterReadAndClearsOnUnfollowOrPrefsChange() = runTest {
        var summaryCalls = 0
        var reloadRequests = 0
        var reloadNowRequests = 0
        val coordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, _, parentIds ->
                    summaryCalls += 1
                    parentIds.associate { it.value to true }
                },
                reloadRequest = { reloadRequests += 1 },
                reloadRequestNow = { reloadNowRequests += 1 },
                nextAskDelayMillis = { 2_000L },
            )

        // Stale seed must NOT remember the thread.
        coordinator.noteFollowedUnreadLoaded(
            followedThreadUnread = mapOf("thread-1" to HomeFollowedThreadUnread(ChannelId("ch-1"), unreadCount = 1)),
            stale = true,
        )
        assertFalse(coordinator.isRememberedForTest(threadChannelId = "thread-1"))

        // Non-stale followed-unread load remembers thread-1.
        coordinator.noteFollowedUnreadLoaded(
            followedThreadUnread = mapOf("thread-1" to HomeFollowedThreadUnread(ChannelId("ch-1"), unreadCount = 1)),
            stale = false,
        )
        assertTrue(coordinator.isRememberedForTest(threadChannelId = "thread-1"))

        // Thread is marked read and drops off followedThreadUnread; next reply reloads directly with 0 summary asks.
        assertEquals(
            FollowedMissDecision.Reload,
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null),
        )
        assertEquals(0, summaryCalls)
        assertEquals(1, reloadRequests)

        // Optimistic local unfollow forgets remembered follow and suppresses non-mention replies.
        coordinator.noteLocalThreadUnfollow("thread-1", HomeThreadUnfollowPhase.Unfollowed, parentMessageId = "parent-1")
        assertFalse(coordinator.isRememberedForTest("parent-1", "thread-1"))
        assertEquals(
            FollowedMissDecision.NotFollowed,
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null),
        )

        // Undo / failed unfollow restores remembered state.
        coordinator.noteLocalThreadUnfollow("thread-1", HomeThreadUnfollowPhase.Restored, parentMessageId = "parent-1")
        assertTrue(coordinator.isRememberedForTest("parent-1", "thread-1"))
        assertEquals(
            FollowedMissDecision.Reload,
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null),
        )
        assertEquals(2, reloadRequests)

        // Confirmed unfollow permanently suppresses until re-followed.
        coordinator.noteLocalThreadUnfollow("thread-1", HomeThreadUnfollowPhase.Unfollowed, parentMessageId = "parent-1")
        coordinator.noteLocalThreadUnfollow("thread-1", HomeThreadUnfollowPhase.Confirmed, parentMessageId = "parent-1")
        assertEquals(
            FollowedMissDecision.NotFollowed,
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null),
        )

        // Remote notification_prefs:updated clears local override & remembered state -> next reply asks.
        coordinator.noteThreadFollowChanged(serverId.value, "thread-1")
        assertEquals(
            FollowedMissDecision.Ask,
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null),
        )
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(1, summaryCalls)
        assertEquals(1, reloadNowRequests)
    }

    @Test
    fun sharedHomeStoreGatingRememberedFollowsAndFetchTriggerHeadersEndToEnd() = runTest {
        val summaryHeaders = mutableListOf<Map<String, String>>()
        val threadAskCalls = mutableListOf<Pair<String, List<String>>>()
        var threadAskAnswer: Map<String, Boolean?> = mapOf("parent-unfollowed" to false)
        var unreadSummaryBody =
            """
            {
              "channels": {
                "thread-followed": {
                  "unreadCount": 1,
                  "hasMention": false,
                  "hasAnyMention": false,
                  "parentChannelId": "ch-1"
                }
              },
              "threadUnread": { "ch-1": { "count": 1, "hasMention": false } }
            }
            """.trimIndent()
        val api =
            object : RaftHomeApi {
                override suspend fun channels(priority: DataRequestPriority) = HomeNetworkResponse(200, "[]")
                override suspend fun directMessages(priority: DataRequestPriority) = HomeNetworkResponse(200, "[]")
                override suspend fun channelUnreadCounts(priority: DataRequestPriority): HomeNetworkResponse {
                    summaryHeaders += currentInboxFetchReasonHeaders()
                    return HomeNetworkResponse(200, unreadSummaryBody)
                }
                override suspend fun serverUnreadSummary(priority: DataRequestPriority) = HomeNetworkResponse(200, "[]")
            }
        val session =
            StoredAuthSession(
                user = StoredAuthUser(id = viewerId, email = "me@slock.ai"),
                accessToken = "token-a",
                refreshToken = "token-r",
                selectedServerId = serverId.value,
                servers = listOf(StoredAuthServer(id = serverId.value, name = "Raft", slug = "raft")),
            )
        val initialHome =
            HomeSnapshot(
                server = ServerSummary(serverId, "Raft", unreadCount = 0),
                currentMember = me,
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("ch-1"),
                            channelId = ChannelId("ch-1"),
                            name = "general",
                            unreadCount = 0,
                            unreadCountKnown = true,
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0,
                followedThreadUnread =
                    mapOf("thread-followed" to HomeFollowedThreadUnread(ChannelId("ch-1"), unreadCount = 1)),
            )
        val store =
            SharedHomeStore(
                authStore = InMemoryRaftAuthSessionStore(session),
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = InMemoryRaftAuthSessionStore(session),
                        api = api,
                        parseHome = { payload, _ ->
                            DataResult.Content(initialHome.copy(server = initialHome.server.copy(id = payload.serverId)))
                        },
                        parseDispatcher = Dispatchers.Unconfined,
                    ),
                scope = backgroundScope,
                fetchChannelThreadSummaries = { _, channelId, parentIds ->
                    threadAskCalls += channelId.value to parentIds.map { it.value }
                    threadAskAnswer
                },
                followedSummaryAskDelayMillis = { 2_000L },
            )

        store.accept(SharedHomeIntent.Start)
        summaryHeaders.clear()

        // 1. Reply into an unknown thread answered `followed: false`: asks summary once, 0 Home unread reloads.
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = serverId.value,
                event = threadUpdatedEvent("thread-unfollowed", "parent-unfollowed", "ch-1"),
            )
        )
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(listOf("ch-1" to listOf("parent-unfollowed")), threadAskCalls)
        assertEquals(0, summaryHeaders.size, "not-followed thread does not reload channels/unread?summary=1")
        assertEquals(
            ActivityKnownThreadFollow.NotFollowed,
            store.knownThreadFollow(serverId, "parent-unfollowed", "thread-unfollowed"),
        )

        // 2. While Home is hidden, a remote NotificationLevelChanged clears that cached `false`.
        store.accept(SharedHomeIntent.SetSurfaceVisible(false))
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = serverId.value,
                event =
                    NotificationLevelChanged(
                        serverId = serverId,
                        scope = "thread",
                        scopeId = "thread-unfollowed",
                        level = "all",
                        prefsVersion = 2L,
                    ),
            )
        )
        assertEquals(
            ActivityKnownThreadFollow.Unknown,
            store.knownThreadFollow(serverId, "parent-unfollowed", "thread-unfollowed"),
        )

        // 3. Return to Home; thread-followed was remembered from boot. Clear it locally as read, then receive a reply:
        // reloads directly in 1.5s with `X-Raft-Fetch-Trigger: followed_not_listed`, 0 summary asks!
        store.accept(SharedHomeIntent.SetSurfaceVisible(true))
        runCurrent()
        summaryHeaders.clear()
        threadAskCalls.clear()
        store.accept(SharedHomeIntent.ProjectThreadUnfollow("thread-followed", HomeThreadUnfollowPhase.Unfollowed))
        store.accept(SharedHomeIntent.ProjectThreadUnfollow("thread-followed", HomeThreadUnfollowPhase.Restored))
        // Simulate read clearing followedThreadUnread via empty summary reload.
        unreadSummaryBody = """{"channels":{},"threadUnread":{}}"""
        threadAskAnswer = mapOf("parent-followed-2" to true)
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = serverId.value,
                event = threadUpdatedEvent("thread-followed-2", "parent-followed-2", "ch-1"),
            )
        )
        advanceTimeBy(2_000L)
        runCurrent()
        // thread-followed-2 confirmed followed -> triggered immediate channels/unread reload with followed_not_listed!
        assertEquals(1, summaryHeaders.size, "confirmed followed triggers immediate reload without second 1.5s wait")
        assertEquals("realtime_fallback", summaryHeaders.single()[RaftFetchReasonHeader])
        assertEquals("followed_not_listed", summaryHeaders.single()[RaftFetchTriggerHeader])
        assertEquals("1", summaryHeaders.single()[RaftFetchCoalescedHeader])
        assertEquals(
            ActivityKnownThreadFollow.Followed,
            store.knownThreadFollow(serverId, "parent-followed", "thread-followed"),
            "thread-followed remains remembered after dropping off unread-only list",
        )

        // Reply into remembered thread-followed reloads directly in 1.5s without asking /channels/ch-1/threads.
        summaryHeaders.clear()
        threadAskCalls.clear()
        unreadSummaryBody =
            """
            {
              "channels": {
                "thread-followed": {
                  "unreadCount": 1,
                  "hasMention": false,
                  "hasAnyMention": false,
                  "parentChannelId": "ch-1"
                }
              },
              "threadUnread": { "ch-1": { "count": 1, "hasMention": false } }
            }
            """.trimIndent()
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = serverId.value,
                event = threadUpdatedEvent("thread-followed", "parent-followed", "ch-1"),
            )
        )
        advanceTimeBy(HOME_FOLLOWED_THREAD_REFRESH_DELAY_MS)
        runCurrent()
        assertEquals(emptyList(), threadAskCalls, "remembered followed thread does not ask summary")
        assertEquals(1, summaryHeaders.size)
        assertEquals("followed_not_listed", summaryHeaders.single()[RaftFetchTriggerHeader])
    }

    @Test
    fun sharedFollowedTaskUnreadStoreSkipsOpenConversationAndSendsFollowedNotListedTrigger() = runTest {
        val foreground = MutableStateFlow(true)
        var openConvId: String? = "task-conv-1"
        val recordedHeaders = mutableListOf<Map<String, String>>()
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse =
                    requestWithHeaders(priority, path, emptyMap(), method, query, serverIdOverride, bodyText)

                override suspend fun requestWithHeaders(
                    priority: DataRequestPriority,
                    path: String,
                    headers: Map<String, String>,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    recordedHeaders += headers
                    return HomeNetworkResponse(200, """{"threads":[]}""")
                }
            }
        val store =
            SharedFollowedTaskUnreadStore(
                dataSource = NetworkFollowedTaskUnreadDataSource(network),
                scope = backgroundScope,
                appForeground = foreground,
                realtimeThrottleMillis = 1_500L,
                isConversationSeenOpen = { _, convId -> convId == openConvId },
            )

        fun taskReply(
            sender: MemberProfile,
            id: String,
            countsUnread: Boolean = true,
            mentions: List<MessageMention> = emptyList(),
        ): MessageNew =
            MessageNew(
                Message(
                    id = MessageId(id),
                    threadId = ThreadId("task-conv-1"),
                    channelId = ChannelId("task-conv-1"),
                    seq = 5L,
                    author = sender,
                    timestampLabel = "2026-12-14T15:00:00Z",
                    body = "update",
                    mentions = mentions,
                    countsUnread = countsUnread,
                    conversationContext = MessageConversationContext(channelKind = ConversationKind.Task),
                )
            )

        // Own reply, non-counting reply without mention, or reply in currently seen open task conversation reloads nothing.
        store.applyRealtimeEvent(serverId.value, taskReply(me, "m-own"), viewerId)
        store.applyRealtimeEvent(serverId.value, taskReply(other, "m-open"), viewerId)
        openConvId = null
        store.applyRealtimeEvent(serverId.value, taskReply(other, "m-history-only", countsUnread = false), viewerId)
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(emptyList(), recordedHeaders)

        // Non-counting reply that explicitly mentions the viewer still reloads; coalesces with normal reply.
        store.applyRealtimeEvent(
            serverId.value,
            taskReply(
                other,
                "m-mention-non-counting",
                countsUnread = false,
                mentions = listOf(MessageMention(type = "user", id = viewerId, name = "me")),
            ),
            viewerId,
        )
        store.applyRealtimeEvent(serverId.value, taskReply(other, "m-2"), viewerId)
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(1, recordedHeaders.size)
        assertEquals("realtime_fallback", recordedHeaders.single()[RaftFetchReasonHeader])
        assertEquals("followed_not_listed", recordedHeaders.single()[RaftFetchTriggerHeader])
        assertEquals("2", recordedHeaders.single()[RaftFetchCoalescedHeader])
    }

    @Test
    fun homeCoalescedRefreshRequestNowWhileInFlightRunsTrailingPassWithoutSecondDelay() = runTest {
        val firstRunGate = CompletableDeferred<Unit>()
        val runs = mutableListOf<Int>()
        val refresh =
            HomeCoalescedRefresh.withCoalescedCount(
                scope = backgroundScope,
                delayMillis = 1_500L,
            ) { coalesced ->
                runs += coalesced
                if (runs.size == 1) firstRunGate.await()
            }

        refresh.request()
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(listOf(1), runs, "first pass is now in flight")

        // requestNow arrives while pass #1 is still suspended; once pass #1 returns, pass #2 must
        // execute immediately with zero second 1.5s delay.
        refresh.requestNow()
        runCurrent()
        assertEquals(listOf(1), runs)

        firstRunGate.complete(Unit)
        runCurrent()
        assertEquals(listOf(1, 1), runs, "trailing pass ran immediately without waiting another 1.5s")
    }

    @Test
    fun lateSummaryFalseCannotOverwriteAuthoritativeFollowedUnreadLoadAndReconnectRecoversPriorFalse() = runTest {
        val gate = CompletableDeferred<Map<String, Boolean?>?>()
        var askMode = 0
        var reloadNowCalls = 0
        var reloadCalls = 0
        val coordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, _, _ ->
                    askMode += 1
                    if (askMode == 1) gate.await() else mapOf("parent-2" to false)
                },
                reloadRequest = { reloadCalls += 1 },
                reloadRequestNow = { reloadNowCalls += 1 },
                nextAskDelayMillis = { 2_000L },
            )

        // Part A: Ask is in flight for thread-1; before it completes, an authoritative Home load serves thread-1.
        assertEquals(
            FollowedMissDecision.Ask,
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null),
        )
        advanceTimeBy(2_000L)
        runCurrent()
        coordinator.noteFollowedUnreadLoaded(
            followedThreadUnread = mapOf("thread-1" to HomeFollowedThreadUnread(ChannelId("ch-1"), unreadCount = 1)),
            stale = false,
        )
        // Late `followed: false` lands afterwards and must be dropped without forgetting thread-1.
        gate.complete(mapOf("parent-1" to false))
        runCurrent()
        assertEquals(
            ActivityKnownThreadFollow.Followed,
            coordinator.knownThreadFollow("parent-1", "thread-1", currentlyListed = false),
        )
        assertTrue(coordinator.isRememberedForTest("parent-1", "thread-1"))
        assertEquals(
            FollowedMissDecision.Reload,
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null),
        )
        assertEquals(1, reloadCalls)
        assertEquals(0, reloadNowCalls)

        // Part B: Thread-2 is answered `followed: false`, suppressing later replies; after reconnect serves
        // thread-2 on the authoritative followed list and the user reads it, the next reply recovers to Reload.
        assertEquals(
            FollowedMissDecision.Ask,
            coordinator.onUnlistedThreadReply(unlistedMiss(2), viewerId, currentlyListed = false, parentMessage = null),
        )
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(
            ActivityKnownThreadFollow.NotFollowed,
            coordinator.knownThreadFollow("parent-2", "thread-2", currentlyListed = false),
        )
        assertEquals(
            FollowedMissDecision.NotFollowed,
            coordinator.onUnlistedThreadReply(unlistedMiss(2), viewerId, currentlyListed = false, parentMessage = null),
        )

        coordinator.noteFollowedUnreadLoaded(
            followedThreadUnread = mapOf("thread-2" to HomeFollowedThreadUnread(ChannelId("ch-1"), unreadCount = 1)),
            stale = false,
        )
        assertEquals(
            ActivityKnownThreadFollow.Followed,
            coordinator.knownThreadFollow("parent-2", "thread-2", currentlyListed = false),
        )
        assertEquals(
            FollowedMissDecision.Reload,
            coordinator.onUnlistedThreadReply(unlistedMiss(2), viewerId, currentlyListed = false, parentMessage = null),
        )
        assertEquals(2, reloadCalls)
    }

    @Test
    fun localThreadFollowAndUnfollowWithoutParentOverrideStaleStateAndGuardInFlightAsks() = runTest {
        val gate = CompletableDeferred<Map<String, Boolean?>?>()
        var reloads = 0
        val coordinator =
            FollowedNotListedCoordinator(
                scope = backgroundScope,
                currentServerId = { serverId.value },
                summaryFetcher = { _, _, _ -> gate.await() },
                reloadRequest = { reloads += 1 },
                reloadRequestNow = { reloads += 1 },
                nextAskDelayMillis = { 2_000L },
            )

        // Queue in-flight ask for thread-1; local follow without explicit parentMessageId arrives mid-flight.
        assertEquals(
            FollowedMissDecision.Ask,
            coordinator.onUnlistedThreadReply(unlistedMiss(1), viewerId, currentlyListed = false, parentMessage = null),
        )
        advanceTimeBy(2_000L)
        runCurrent()
        coordinator.noteLocalThreadFollow("thread-1")
        gate.complete(mapOf("parent-1" to false))
        runCurrent()

        // Local follow wins even over externalFollowed = false and late summary `false`.
        assertEquals(
            ActivityKnownThreadFollow.Followed,
            coordinator.knownThreadFollow("parent-1", "thread-1", currentlyListed = false, externalFollowed = false),
        )
        assertEquals(
            FollowedMissDecision.Reload,
            coordinator.onUnlistedThreadReply(
                unlistedMiss(1),
                viewerId,
                currentlyListed = false,
                parentMessage = null,
                externalFollowed = false,
            ),
        )
        assertEquals(1, reloads)

        // Unfollow without explicit parentMessageId -> Restored restores local follow; remote prefs frame clears it.
        coordinator.noteLocalThreadUnfollow("thread-1", HomeThreadUnfollowPhase.Unfollowed)
        assertEquals(
            ActivityKnownThreadFollow.UnfollowedHere,
            coordinator.knownThreadFollow("parent-1", "thread-1", currentlyListed = false),
        )
        coordinator.noteLocalThreadUnfollow("thread-1", HomeThreadUnfollowPhase.Restored)
        assertEquals(
            ActivityKnownThreadFollow.Followed,
            coordinator.knownThreadFollow("parent-1", "thread-1", currentlyListed = false),
        )
        coordinator.noteThreadFollowChanged(serverId.value, "thread-1")
        assertEquals(
            ActivityKnownThreadFollow.Unknown,
            coordinator.knownThreadFollow("parent-1", "thread-1", currentlyListed = false),
        )
    }

    @Test
    fun sharedHomeStoreGuardsUnmatchedRestoredHiddenStalePrefsVersionAndActivityFollowWithoutParent() = runTest {
        var dmListCalls = 0
        var unreadCalls = 0
        val api =
            object : RaftHomeApi {
                override suspend fun channels(priority: DataRequestPriority) = HomeNetworkResponse(200, "[]")
                override suspend fun directMessages(priority: DataRequestPriority): HomeNetworkResponse {
                    dmListCalls += 1
                    return HomeNetworkResponse(200, "[]")
                }
                override suspend fun channelUnreadCounts(priority: DataRequestPriority): HomeNetworkResponse {
                    unreadCalls += 1
                    return HomeNetworkResponse(200, """{"channels":{},"threadUnread":{}}""")
                }
                override suspend fun serverUnreadSummary(priority: DataRequestPriority) = HomeNetworkResponse(200, "[]")
            }
        val session =
            StoredAuthSession(
                user = StoredAuthUser(id = viewerId, email = "me@slock.ai"),
                accessToken = "token-a",
                refreshToken = "token-r",
                selectedServerId = serverId.value,
                servers = listOf(StoredAuthServer(id = serverId.value, name = "Raft", slug = "raft")),
            )
        val initialHome =
            HomeSnapshot(
                server = ServerSummary(serverId, "Raft", unreadCount = 0),
                currentMember = me,
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("ch-1"),
                            channelId = ChannelId("ch-1"),
                            name = "general",
                            unreadCount = 0,
                            unreadCountKnown = true,
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0,
                followedThreadUnread =
                    mapOf("thread-followed" to HomeFollowedThreadUnread(ChannelId("ch-1"), unreadCount = 1)),
            )
        val store =
            SharedHomeStore(
                authStore = InMemoryRaftAuthSessionStore(session),
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = InMemoryRaftAuthSessionStore(session),
                        api = api,
                        parseHome = { payload, _ ->
                            DataResult.Content(initialHome.copy(server = initialHome.server.copy(id = payload.serverId)))
                        },
                        parseDispatcher = Dispatchers.Unconfined,
                    ),
                scope = backgroundScope,
                fetchChannelThreadSummaries = { _, _, _ -> mapOf("parent-followed" to true) },
                followedSummaryAskDelayMillis = { 2_000L },
            )

        store.accept(SharedHomeIntent.Start)
        dmListCalls = 0
        unreadCalls = 0

        // 1. Confirmed local unfollow followed by a spurious/unmatched Restored must NOT erase UnfollowedHere.
        store.accept(SharedHomeIntent.ProjectThreadUnfollow("thread-followed", HomeThreadUnfollowPhase.Unfollowed))
        store.accept(SharedHomeIntent.ProjectThreadUnfollow("thread-followed", HomeThreadUnfollowPhase.Confirmed))
        store.accept(SharedHomeIntent.ProjectThreadUnfollow("thread-followed", HomeThreadUnfollowPhase.Restored))
        assertEquals(
            ActivityKnownThreadFollow.UnfollowedHere,
            store.knownThreadFollow(serverId, "parent-followed", "thread-followed"),
        )
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = serverId.value,
                event = threadUpdatedEvent("thread-followed", "parent-followed", "ch-1"),
            )
        )
        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(0, unreadCalls, "spurious Restored after Confirmed must not re-enable reloads")

        // 2. Activity local follow without parentChannelId records local follow in coordinator without a DM list fetch.
        store.applyLocalViewerStateWrite(
            SyncCoreViewerStateWrite.ThreadFollowChanged(
                owner =
                    SyncCoreLocalWriteOwner(
                        environmentId = "https://api.raft.build",
                        serverId = serverId.value,
                        principalId = viewerId,
                    ),
                channelId = ChannelId("thread-activity-no-parent"),
                following = true,
                parentChannelId = null,
                taskId = null,
            )
        )
        runCurrent()
        assertEquals(
            ActivityKnownThreadFollow.Followed,
            store.knownThreadFollow(serverId, "parent-activity", "thread-activity-no-parent"),
        )
        assertEquals(0, dmListCalls)

        // 3. Stale prefsVersion while Home is hidden must NOT clear a newer local follow.
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = serverId.value,
                event =
                    NotificationLevelChanged(
                        serverId = serverId,
                        scope = "thread",
                        scopeId = "thread-activity-no-parent",
                        level = "all",
                        prefsVersion = 5L,
                    ),
            )
        )
        store.accept(
            SharedHomeIntent.NoteLoungeThreadFollowed(
                serverId = serverId.value,
                parentChannelId = "ch-1",
                threadChannelId = "thread-activity-no-parent",
            )
        )
        store.accept(SharedHomeIntent.SetSurfaceVisible(false))
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = serverId.value,
                event =
                    NotificationLevelChanged(
                        serverId = serverId,
                        scope = "thread",
                        scopeId = "thread-activity-no-parent",
                        level = "none",
                        prefsVersion = 3L,
                    ),
            )
        )
        assertEquals(
            ActivityKnownThreadFollow.Followed,
            store.knownThreadFollow(serverId, "parent-activity", "thread-activity-no-parent"),
            "hidden stale prefsVersion must be ignored",
        )
    }

    private fun unlistedMiss(
        index: Int,
        parentChannelId: String = "ch-1",
        sender: MemberProfile = other,
        replyId: String = "reply-$index",
        mentions: List<MessageMention> = emptyList(),
        isUnread: Boolean = sender.id.value != viewerId,
    ): FollowedThreadMiss {
        val threadId = "thread-$index"
        val parentId = "parent-$index"
        val reply =
            Message(
                id = MessageId(replyId),
                threadId = ThreadId(threadId),
                channelId = ChannelId(threadId),
                seq = index.toLong() + 10L,
                author = sender,
                timestampLabel = "2026-12-14T15:00:00Z",
                body = "reply $index",
                mentions = mentions,
            )
        return FollowedThreadMiss(
            parentMessageId = parentId,
            threadChannelId = threadId,
            parentChannelId = parentChannelId,
            parentChannelType = "channel",
            replyChannelType = "thread",
            latestReply = reply,
            isUnreadForViewer = isUnread,
        )
    }

    private fun threadUpdatedEvent(
        threadChannelId: String,
        parentMessageId: String,
        parentChannelId: String,
        senderId: String = otherUserId,
    ): ThreadUpdated =
        ThreadUpdated(
            parentMessageId = MessageId(parentMessageId),
            threadChannelId = ChannelId(threadChannelId),
            replyCount = 2,
            lastReplyAt = "2026-12-14T15:00:00Z",
            participantIds = listOf(MemberId(senderId)),
            parentChannelId = ChannelId(parentChannelId),
            parentChannelType = "channel",
            latestReplyChannelType = "thread",
            latestReply =
                ReplyPreview(
                    messageId = "reply-$threadChannelId",
                    seq = 11L,
                    content = "hello",
                    senderId = senderId,
                    senderType = "user",
                    senderName = "Other",
                    createdAt = "2026-12-14T15:00:00Z",
                ),
        )
}
