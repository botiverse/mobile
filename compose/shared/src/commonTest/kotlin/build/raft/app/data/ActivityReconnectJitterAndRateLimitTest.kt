package build.raft.app.data

import build.raft.app.model.ServerId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * `#wg-mobile-sync:#543` / `#proj-o11y:#79`:
 * - Activity/Home, Activity unread summary, and followed-task unread share ONE random `afterDrop`
 *   reconnect delay so they fire as a single catch-up wave instead of three separate timers.
 * - HTTP `429` on Activity unread summary keeps cached counts marked stale and schedules a retry
 *   honoring `Retry-After` (or capped backoff when missing).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityReconnectJitterAndRateLimitTest {

    @Test
    fun afterDropReconnectSharesOneDelayAcrossActivityUnreadSummaryAndFollowedTasks() = runTest {
        var randomDraws = 0
        val sharedScheduler =
            RaftAfterDropCatchUpScheduler(
                scope = backgroundScope,
                delayMillis = {
                    randomDraws += 1
                    7_500L
                },
            )
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        val appForeground = MutableStateFlow(true)
        val activityRefreshTimes = mutableListOf<Long>()
        val unreadFetchTimes = mutableListOf<Long>()
        val followedFetchTimes = mutableListOf<Long>()

        val homeShellStore =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = {},
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { testScheduler.currentTime },
                freshnessLiveConnectionToken = { null },
                refreshActivityForFreshness = {
                    activityRefreshTimes += testScheduler.currentTime
                    true
                },
                afterDropCatchUpScheduler = sharedScheduler,
            )
        homeShellStore.dispatch(SharedHomeShellIntent.SetSelectedTab("activity"))
        homeShellStore.setFreshnessScope(serverId = "server-1", visible = true)

        var socketDownMs: Long? = null
        val owner = ProcessActivityUnreadOwner(environmentId = "prod", accountId = "user-1", serverId = "server-1")
        val unreadStore =
            ProcessActivityUnreadStore(
                fetchSummary = { _, _ ->
                    unreadFetchTimes += testScheduler.currentTime
                    DataResult.Content(ActivityUnreadSummarySnapshot(totalUnreadCount = 2, totalCount = 4))
                },
                ownerResolver = { serverId -> owner.takeIf { serverId == "server-1" } },
                scope = backgroundScope,
                throttleMillis = 0L,
                nowMillis = { testScheduler.currentTime },
                appForeground = appForeground,
                socketDownForMillis = { socketDownMs },
                afterDropCatchUpScheduler = sharedScheduler,
            )
        val lifecycleJob = unreadStore.followAppLifecycle()
        unreadStore.ensure(ServerId("server-1"), reason = "initial")
        runCurrent()
        assertEquals(1, unreadFetchTimes.size)

        // Foreground return while socket is down within the 3m valve defers the summary read.
        appForeground.value = false
        runCurrent()
        socketDownMs = 5_000L
        appForeground.value = true
        runCurrent()
        assertEquals(1, unreadFetchTimes.size, "summary refresh deferred until socket reconnect")

        val followedStore =
            SharedFollowedTaskUnreadStore(
                dataSource =
                    object : FollowedTaskUnreadDataSource {
                        override suspend fun readUnreadTaskConversationIds(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<String> {
                            followedFetchTimes += testScheduler.currentTime
                            return emptySet()
                        }
                    },
                scope = backgroundScope,
                appForeground = appForeground,
                afterDropCatchUpScheduler = sharedScheduler,
            )

        // All three react to the same afterDrop reconnect: ONE shared random delay (7_500 ms).
        socketDownMs = null
        freshness.tryEmit(
            RaftFreshnessEvent(
                trigger = RaftFreshnessTrigger.Reconnect,
                serverId = "server-1",
                transportEpoch = 2L,
                afterDrop = true,
            )
        )
        unreadStore.onRealtimeReconnected(ServerId("server-1"), afterDrop = true)
        followedStore.onRealtimeReconnected("server-1", afterDrop = true)
        runCurrent()

        assertEquals(1, randomDraws, "all three surfaces share ONE random delay draw")
        assertEquals(emptyList(), activityRefreshTimes, "Activity refresh waits for afterDrop jitter")
        assertEquals(1, unreadFetchTimes.size, "unread summary waits for afterDrop jitter")
        assertEquals(emptyList(), followedFetchTimes, "followed-task unread waits for afterDrop jitter")

        advanceTimeBy(7_499)
        runCurrent()
        assertEquals(emptyList(), activityRefreshTimes)
        assertEquals(1, unreadFetchTimes.size)
        assertEquals(emptyList(), followedFetchTimes)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(7_500L), activityRefreshTimes, "Activity fires at the shared delay")
        assertEquals(listOf(0L, 7_500L), unreadFetchTimes, "unread summary fires on the same timer")
        assertEquals(listOf(7_500L), followedFetchTimes, "followed-task unread fires on the same timer")

        // A non-afterDrop reconnect (e.g. app-opened reconnect) still runs immediately without delay.
        freshness.tryEmit(
            RaftFreshnessEvent(
                trigger = RaftFreshnessTrigger.Reconnect,
                serverId = "server-1",
                transportEpoch = 3L,
                afterDrop = false,
            )
        )
        followedStore.onRealtimeReconnected("server-1", afterDrop = false)
        runCurrent()
        assertEquals(listOf(7_500L, 7_500L), activityRefreshTimes)
        assertEquals(listOf(7_500L, 7_500L), followedFetchTimes)
        assertEquals(1, randomDraws, "non-afterDrop reconnect does not draw a jitter delay")

        lifecycleJob.cancel()
        homeShellStore.clear()
        followedStore.clear()
    }

    @Test
    fun nonAfterDropEventCancelsPendingAfterDropActivityCatchUpWithoutDoubling() = runTest {
        val sharedScheduler = RaftAfterDropCatchUpScheduler(scope = backgroundScope, delayMillis = { 10_000L })
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        val activityRefreshTimes = mutableListOf<Long>()
        val homeShellStore =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = {},
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { testScheduler.currentTime },
                freshnessLiveConnectionToken = { null },
                refreshActivityForFreshness = {
                    activityRefreshTimes += testScheduler.currentTime
                    true
                },
                afterDropCatchUpScheduler = sharedScheduler,
            )
        homeShellStore.dispatch(SharedHomeShellIntent.SetSelectedTab("activity"))
        homeShellStore.setFreshnessScope(serverId = "server-1", visible = true)
        runCurrent()

        freshness.tryEmit(
            RaftFreshnessEvent(
                trigger = RaftFreshnessTrigger.Reconnect,
                serverId = "server-1",
                transportEpoch = 2L,
                afterDrop = true,
            )
        )
        runCurrent()
        assertEquals(emptyList(), activityRefreshTimes)

        // NetworkRestored arrives 2 s in: runs immediately and cancels the pending delayed catch-up.
        advanceTimeBy(2_000)
        freshness.tryEmit(RaftFreshnessEvent(trigger = RaftFreshnessTrigger.NetworkRestored))
        runCurrent()
        assertEquals(listOf(2_000L), activityRefreshTimes)

        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(listOf(2_000L), activityRefreshTimes, "cancelled afterDrop timer must not double-fetch")
        homeShellStore.clear()
    }

    @Test
    fun duplicateSameEpochAndIgnoredEventsDoNotDropPendingAfterDropActivityCatchUp() = runTest {
        val sharedScheduler = RaftAfterDropCatchUpScheduler(scope = backgroundScope, delayMillis = { 8_000L })
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        val activityRefreshTimes = mutableListOf<Long>()
        val homeShellStore =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = {},
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { testScheduler.currentTime },
                freshnessLiveConnectionToken = { null },
                refreshActivityForFreshness = {
                    activityRefreshTimes += testScheduler.currentTime
                    true
                },
                afterDropCatchUpScheduler = sharedScheduler,
            )
        homeShellStore.dispatch(SharedHomeShellIntent.SetSelectedTab("activity"))
        homeShellStore.setFreshnessScope(serverId = "server-1", visible = true)
        runCurrent()

        // Production reconnect emits Reconnect twice with the same transportEpoch: connected, then rooms:joined.
        freshness.tryEmit(
            RaftFreshnessEvent(
                trigger = RaftFreshnessTrigger.Reconnect,
                serverId = "server-1",
                transportEpoch = 11L,
                afterDrop = true,
            )
        )
        runCurrent()
        advanceTimeBy(50)
        // Same-epoch rooms:joined, another server's Reconnect, and Foreground must not drop the pending wait.
        freshness.tryEmit(
            RaftFreshnessEvent(
                trigger = RaftFreshnessTrigger.Reconnect,
                serverId = "server-1",
                transportEpoch = 11L,
                afterDrop = true,
            )
        )
        freshness.tryEmit(
            RaftFreshnessEvent(
                trigger = RaftFreshnessTrigger.Reconnect,
                serverId = "server-2",
                transportEpoch = 3L,
                afterDrop = true,
            )
        )
        freshness.tryEmit(RaftFreshnessEvent(trigger = RaftFreshnessTrigger.Foreground))
        runCurrent()
        assertEquals(emptyList(), activityRefreshTimes)

        advanceTimeBy(7_950)
        runCurrent()
        assertEquals(listOf(8_000L), activityRefreshTimes, "delayed afterDrop catch-up still fires once at 8s")
        homeShellStore.clear()
    }

    @Test
    fun twoHomeShellStoresOnSameServerShareAfterDropTimerWithoutClobbering() = runTest {
        var draws = 0
        val sharedScheduler =
            RaftAfterDropCatchUpScheduler(
                scope = backgroundScope,
                delayMillis = {
                    draws += 1
                    6_000L
                },
            )
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        val windowATimes = mutableListOf<Long>()
        val windowBTimes = mutableListOf<Long>()

        fun makeShell(times: MutableList<Long>): SharedHomeShellStore =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = {},
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { testScheduler.currentTime },
                freshnessLiveConnectionToken = { null },
                refreshActivityForFreshness = {
                    times += testScheduler.currentTime
                    true
                },
                afterDropCatchUpScheduler = sharedScheduler,
            ).also {
                it.dispatch(SharedHomeShellIntent.SetSelectedTab("activity"))
                it.setFreshnessScope(serverId = "server-1", visible = true)
            }

        val shellA = makeShell(windowATimes)
        val shellB = makeShell(windowBTimes)
        runCurrent()

        freshness.tryEmit(
            RaftFreshnessEvent(
                trigger = RaftFreshnessTrigger.Reconnect,
                serverId = "server-1",
                transportEpoch = 4L,
                afterDrop = true,
            )
        )
        runCurrent()
        assertEquals(1, draws)
        assertEquals(emptyList(), windowATimes)
        assertEquals(emptyList(), windowBTimes)

        advanceTimeBy(6_000)
        runCurrent()
        assertEquals(listOf(6_000L), windowATimes)
        assertEquals(listOf(6_000L), windowBTimes)
        shellA.clear()
        shellB.clear()
    }

    @Test
    fun externalSchedulerCancelAndShellResetReleaseFreshnessGateForSubsequentReconnects() = runTest {
        val sharedScheduler = RaftAfterDropCatchUpScheduler(scope = backgroundScope, delayMillis = { 5_000L })
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        val activityRefreshTimes = mutableListOf<Long>()
        val homeShellStore =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = {},
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { testScheduler.currentTime },
                freshnessLiveConnectionToken = { null },
                refreshActivityForFreshness = {
                    activityRefreshTimes += testScheduler.currentTime
                    true
                },
                afterDropCatchUpScheduler = sharedScheduler,
            )
        homeShellStore.dispatch(SharedHomeShellIntent.SetSelectedTab("activity"))
        homeShellStore.setFreshnessScope(serverId = "server-1", visible = true)
        runCurrent()

        freshness.tryEmit(
            RaftFreshnessEvent(
                trigger = RaftFreshnessTrigger.Reconnect,
                serverId = "server-1",
                transportEpoch = 2L,
                afterDrop = true,
            )
        )
        runCurrent()
        // External cancelServer drops the pending wait and must release freshnessGate so later reconnects work.
        sharedScheduler.cancelServer("server-1")
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(emptyList(), activityRefreshTimes)

        freshness.tryEmit(
            RaftFreshnessEvent(
                trigger = RaftFreshnessTrigger.Reconnect,
                serverId = "server-1",
                transportEpoch = 3L,
                afterDrop = true,
            )
        )
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf(10_000L), activityRefreshTimes, "subsequent reconnect fires cleanly after cancelServer")

        // Route hidden during wait defers catch-up until visible again.
        freshness.tryEmit(
            RaftFreshnessEvent(
                trigger = RaftFreshnessTrigger.Reconnect,
                serverId = "server-1",
                transportEpoch = 4L,
                afterDrop = true,
            )
        )
        runCurrent()
        homeShellStore.setFreshnessScope(serverId = "server-1", visible = false)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf(10_000L), activityRefreshTimes, "hidden route does not run while off-screen")

        homeShellStore.setFreshnessScope(serverId = "server-1", visible = true)
        runCurrent()
        assertEquals(listOf(10_000L, 15_000L), activityRefreshTimes, "deferred afterDrop catch-up drains on return")

        // reset() cancels any pending afterDrop wait without firing stale work.
        freshness.tryEmit(
            RaftFreshnessEvent(
                trigger = RaftFreshnessTrigger.Reconnect,
                serverId = "server-1",
                transportEpoch = 5L,
                afterDrop = true,
            )
        )
        runCurrent()
        homeShellStore.reset()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(listOf(10_000L, 15_000L), activityRefreshTimes)
        homeShellStore.clear()
    }

    @Test
    fun processActivityUnread429WithRetryAfterKeepsCachedCountStaleAndRetries() = runTest {
        val owner = ProcessActivityUnreadOwner(environmentId = "prod", accountId = "user-1", serverId = "server-1")
        val responses =
            ArrayDeque<DataResult<ActivityUnreadSummarySnapshot>>(
                listOf(
                    DataResult.Content(ActivityUnreadSummarySnapshot(totalUnreadCount = 3, totalCount = 5)),
                    DataResult.Error(
                        ScreenError(
                            code = "http_429",
                            retryable = true,
                            serverCode = RateLimitedErrorCode,
                            retryAfterSeconds = 6L,
                        )
                    ),
                    DataResult.Content(ActivityUnreadSummarySnapshot(totalUnreadCount = 1, totalCount = 5)),
                )
            )
        val fetchTimes = mutableListOf<Long>()
        val observedRetryAfters = mutableListOf<Long?>()
        val store =
            ProcessActivityUnreadStore(
                fetchSummary = { _, _ ->
                    fetchTimes += testScheduler.currentTime
                    responses.removeFirst()
                },
                ownerResolver = { serverId -> owner.takeIf { serverId == "server-1" } },
                scope = backgroundScope,
                throttleMillis = 0L,
                nowMillis = { testScheduler.currentTime },
                appForeground = MutableStateFlow(true),
                staleRetryDelayMillis = { attempt, retryAfterMillis ->
                    observedRetryAfters += retryAfterMillis
                    raftStaleRecoveryDelayMillis(attempt, retryAfterMillis, FixedMidRandom)
                },
            )

        store.ensure(ServerId("server-1"), reason = "initial")
        runCurrent()
        assertEquals(3, store.currentProjection(ServerId("server-1")).totalUnreadCount)
        assertEquals(ActivityUnreadSummaryFreshness.Fresh, store.currentProjection(ServerId("server-1")).freshness)

        store.refresh(ServerId("server-1"), reason = "reconnect")
        runCurrent()

        val staleProjection = store.currentProjection(ServerId("server-1"))
        assertEquals(3, staleProjection.totalUnreadCount, "429 keeps cached unread count")
        assertEquals(ActivityUnreadSummaryFreshness.Stale, staleProjection.freshness, "429 marks projection Stale instead of Error")
        assertNull(staleProjection.errorCode)
        assertEquals(listOf<Long?>(6_000L), observedRetryAfters)

        advanceTimeBy(5_999)
        runCurrent()
        assertEquals(2, fetchTimes.size)

        advanceTimeBy(1)
        runCurrent()
        val recovered = store.currentProjection(ServerId("server-1"))
        assertEquals(3, fetchTimes.size, "scheduled retry fires after Retry-After")
        assertEquals(1, recovered.totalUnreadCount)
        assertEquals(ActivityUnreadSummaryFreshness.Fresh, recovered.freshness)
    }

    @Test
    fun processActivityUnread429WithoutRetryAfterUsesCappedBackoff() = runTest {
        val owner = ProcessActivityUnreadOwner(environmentId = "prod", accountId = "user-1", serverId = "server-1")
        val responses =
            ArrayDeque<DataResult<ActivityUnreadSummarySnapshot>>(
                listOf(
                    DataResult.Content(ActivityUnreadSummarySnapshot(totalUnreadCount = 4, totalCount = 6)),
                    DataResult.Error(
                        ScreenError(
                            code = "http_429",
                            retryable = true,
                            serverCode = RateLimitedErrorCode,
                            retryAfterSeconds = null,
                        )
                    ),
                    DataResult.Content(ActivityUnreadSummarySnapshot(totalUnreadCount = 2, totalCount = 6)),
                )
            )
        val fetchTimes = mutableListOf<Long>()
        val store =
            ProcessActivityUnreadStore(
                fetchSummary = { _, _ ->
                    fetchTimes += testScheduler.currentTime
                    responses.removeFirst()
                },
                ownerResolver = { serverId -> owner.takeIf { serverId == "server-1" } },
                scope = backgroundScope,
                throttleMillis = 0L,
                nowMillis = { testScheduler.currentTime },
                appForeground = MutableStateFlow(true),
                staleRetryDelayMillis = { attempt, retryAfterMillis ->
                    raftStaleRecoveryDelayMillis(attempt, retryAfterMillis, FixedMidRandom)
                },
            )

        store.ensure(ServerId("server-1"), reason = "initial")
        runCurrent()
        store.refresh(ServerId("server-1"), reason = "reconnect")
        runCurrent()
        assertEquals(ActivityUnreadSummaryFreshness.Stale, store.currentProjection(ServerId("server-1")).freshness)

        advanceTimeBy(RaftStaleRecoveryBackoffMillis.first() - 1)
        runCurrent()
        assertEquals(2, fetchTimes.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(3, fetchTimes.size)
        assertEquals(2, store.currentProjection(ServerId("server-1")).totalUnreadCount)
        assertEquals(ActivityUnreadSummaryFreshness.Fresh, store.currentProjection(ServerId("server-1")).freshness)
    }

    private companion object {
        val FixedMidRandom =
            object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextDouble(): Double = 0.5
            }
    }
}
