package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class SharedHomeShellStoreFreshnessTest {
    @Test
    fun failedHomeCatchUpDoesNotConsumeCoalesceWindowAndRetriesOnNextNetworkRestored() = runTest {
        var nowMs = 1_000L
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        val homeResults = ArrayDeque(listOf(false, true, true))
        var homeRefreshAttempts = 0
        val triggered = mutableListOf<Triple<RaftFreshnessTrigger, String, String>>()

        val store =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = {},
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { nowMs },
                freshnessLiveConnectionToken = { null },
                refreshHomeForFreshness = {
                    homeRefreshAttempts += 1
                    homeResults.removeFirst()
                },
            )
        store.dispatch(SharedHomeShellIntent.SetSelectedTab("home"))
        store.setFreshnessScope(
            serverId = "server-1",
            visible = true,
            onTriggered = { trigger, serverId, tab, _ ->
                triggered += Triple(trigger, serverId, tab)
            },
        )
        runCurrent()

        // First catch-up fails: must NOT consume the 10 s coalesce window.
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
        runCurrent()
        assertEquals(1, homeRefreshAttempts)

        // Second NetworkRestored 1 s later retries immediately and succeeds.
        nowMs = 2_000L
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
        runCurrent()
        assertEquals(2, homeRefreshAttempts)

        // Third NetworkRestored 1 s after success is coalesced inside the 10 s window.
        nowMs = 3_000L
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
        runCurrent()
        assertEquals(2, homeRefreshAttempts)

        // A new socket connection (transportEpoch) bypasses the 10 s coalesce window.
        nowMs = 4_000L
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = "server-1", transportEpoch = 2L))
        runCurrent()
        assertEquals(3, homeRefreshAttempts)
        assertEquals(
            listOf(
                Triple(RaftFreshnessTrigger.NetworkRestored, "server-1", "home"),
                Triple(RaftFreshnessTrigger.NetworkRestored, "server-1", "home"),
                Triple(RaftFreshnessTrigger.Reconnect, "server-1", "home"),
            ),
            triggered,
        )
        store.clear()
    }

    @Test
    fun hiddenOrIneligibleTabHoldsReconnectAndDrainsWhenEligibleRouteShows() = runTest {
        var nowMs = 1_000L
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        var homeRefreshAttempts = 0
        var activityRefreshAttempts = 0
        val triggered = mutableListOf<Pair<RaftFreshnessTrigger, String>>()

        val store =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = {},
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { nowMs },
                freshnessLiveConnectionToken = { null },
                refreshHomeForFreshness = {
                    homeRefreshAttempts += 1
                    true
                },
                refreshActivityForFreshness = {
                    activityRefreshAttempts += 1
                    true
                },
            )
        store.dispatch(SharedHomeShellIntent.SetSelectedTab("more"))
        store.setFreshnessScope(
            serverId = "server-1",
            visible = true,
            onTriggered = { trigger, _, tab, _ -> triggered += trigger to tab },
        )
        runCurrent()

        // Reconnect while on More is held, not dropped.
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = "server-1", transportEpoch = 1L))
        runCurrent()
        assertEquals(0, homeRefreshAttempts)
        assertEquals(0, activityRefreshAttempts)

        // Returning to Home drains the held reconnect.
        store.dispatch(SharedHomeShellIntent.SetSelectedTab("home"))
        runCurrent()
        assertEquals(1, homeRefreshAttempts)
        assertEquals(listOf(RaftFreshnessTrigger.Reconnect to "home"), triggered)

        // Switching to Activity while hidden holds NetworkRestored until visible again.
        store.dispatch(SharedHomeShellIntent.SetSelectedTab("activity"))
        store.setFreshnessScope(
            serverId = "server-1",
            visible = false,
            onTriggered = { trigger, _, tab, _ -> triggered += trigger to tab },
        )
        runCurrent()

        nowMs = 20_000L
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
        runCurrent()
        assertEquals(0, activityRefreshAttempts)

        store.setFreshnessScope(
            serverId = "server-1",
            visible = true,
            onTriggered = { trigger, _, tab, _ -> triggered += trigger to tab },
        )
        runCurrent()
        assertEquals(1, activityRefreshAttempts)
        assertEquals(
            listOf(
                RaftFreshnessTrigger.Reconnect to "home",
                RaftFreshnessTrigger.NetworkRestored to "activity",
            ),
            triggered,
        )
        store.clear()
    }

    @Test
    fun foregroundSignalIsIgnoredByShellFreshnessGate() = runTest {
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        var homeRefreshAttempts = 0

        val store =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = {},
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { 1_000L },
                freshnessLiveConnectionToken = { null },
                refreshHomeForFreshness = {
                    homeRefreshAttempts += 1
                    true
                },
            )
        store.dispatch(SharedHomeShellIntent.SetSelectedTab("home"))
        store.setFreshnessScope(serverId = "server-1", visible = true)
        runCurrent()

        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground))
        runCurrent()
        assertEquals(0, homeRefreshAttempts)
        store.clear()
    }

    @Test
    fun silentPullSharesFreshnessEntryAndDebouncesWithin10s() = runTest {
        var nowMs = 1_000L
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        var homeRefreshAttempts = 0

        val store =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = {},
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { nowMs },
                freshnessLiveConnectionToken = { 7L },
                refreshHomeForFreshness = {
                    homeRefreshAttempts += 1
                    true
                },
            )
        store.dispatch(SharedHomeShellIntent.SetSelectedTab("home"))
        store.setFreshnessScope(serverId = "server-1", visible = true)
        runCurrent()

        // First silent pull triggers Home catch-up.
        store.requestSilentPull()
        runCurrent()
        assertEquals(1, homeRefreshAttempts)

        // Second silent pull inside 10 s is debounced.
        nowMs = 5_000L
        store.requestSilentPull()
        runCurrent()
        assertEquals(1, homeRefreshAttempts)

        // After 10 s (even inside 60 s unbroken socket window), silent pull runs again.
        nowMs = 11_000L
        store.requestSilentPull()
        runCurrent()
        assertEquals(2, homeRefreshAttempts)
        store.clear()
    }

    @Test
    fun activitySilentPullSharesShellFreshnessGateAndUsesSilentHook() = runTest {
        var nowMs = 1_000L
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        var activityFreshnessAttempts = 0
        var activitySilentAttempts = 0

        val store =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = {},
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { nowMs },
                freshnessLiveConnectionToken = { 7L },
                refreshActivityForFreshness = {
                    activityFreshnessAttempts += 1
                    true
                },
                refreshActivityForSilentPull = {
                    activitySilentAttempts += 1
                    true
                },
            )
        store.dispatch(SharedHomeShellIntent.SetSelectedTab("activity"))
        store.setFreshnessScope(serverId = "server-1", visible = true)
        runCurrent()

        // Activity SilentPull routes through shell's gate and uses the silent (no header spinner) hook.
        store.dispatch(SharedHomeShellIntent.Activity(SharedActivityIntent.SilentPull))
        runCurrent()
        assertEquals(1, activitySilentAttempts)
        assertEquals(0, activityFreshnessAttempts)

        // NetworkRestored inside 10 s shares the same gate and coalesces.
        nowMs = 4_000L
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
        runCurrent()
        assertEquals(0, activityFreshnessAttempts)

        // After 10 s, Activity SilentPull runs again.
        nowMs = 11_000L
        store.dispatch(SharedHomeShellIntent.Activity(SharedActivityIntent.SilentPull))
        runCurrent()
        assertEquals(2, activitySilentAttempts)
        store.clear()
    }

    @Test
    fun presenceEventsDoNotSuppressSilentPullAndHomeSilentPullRefreshesBadges() = runTest {
        var nowMs = 1_000L
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        var homeRefreshAttempts = 0
        val badgeSummaryCalls = mutableListOf<Pair<String?, String>>()
        val searchSavedIntents = mutableListOf<SharedHomeSearchSavedIntent>()

        val store =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = { searchSavedIntents += it },
                refreshActivitySummary = { serverId, reason -> badgeSummaryCalls += serverId to reason },
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { nowMs },
                freshnessLiveConnectionToken = { 7L },
                refreshHomeForFreshness = {
                    homeRefreshAttempts += 1
                    true
                },
            )
        store.dispatch(SharedHomeShellIntent.SetSelectedTab("home"))
        store.setFreshnessScope(serverId = "server-1", visible = true)
        runCurrent()

        // Presence noise must not reset the 10 s silent-pull window.
        store.acceptRealtimeEvent(
            "server-1",
            MemberPresenceUpdated(memberId = MemberId("agent-1"), presence = Presence.Active),
        )
        nowMs = 3_000L
        store.requestSilentPull()
        runCurrent()
        assertEquals(1, homeRefreshAttempts)
        assertEquals(listOf<Pair<String?, String>>("server-1" to "silent_home_pull"), badgeSummaryCalls)
        assertEquals(listOf<SharedHomeSearchSavedIntent>(SharedHomeSearchSavedIntent.RefreshSaved), searchSavedIntents)

        // A Home-affecting realtime event does count as a recent sync within 10 s.
        nowMs = 15_000L
        store.acceptRealtimeEvent(
            "server-1",
            PerReceiverReadStateChanged(
                serverId = ServerId("server-1"),
                scopes = listOf(PerReceiverReadStateScope(ChannelId("ch-1"), maxReadSeq = 10L, readStateVersion = 2L)),
            ),
        )
        nowMs = 17_000L
        store.requestSilentPull()
        runCurrent()
        assertEquals(1, homeRefreshAttempts)
        store.clear()
    }

    @Test
    fun homeCatchUpInFlightSpansRealSuspendedRefreshDuration() = runTest {
        val nowMs = 1_000L
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        val refreshGate = CompletableDeferred<Boolean>()
        val store =
            SharedHomeShellStore(
                homeState = MutableStateFlow(SharedHomeState()),
                activityState = MutableStateFlow(SharedActivityState()),
                searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                dispatchHome = {},
                dispatchActivity = {},
                dispatchSearchSaved = {},
                scope = backgroundScope,
                freshness = freshness,
                freshnessNowMillis = { nowMs },
                freshnessLiveConnectionToken = { 9L },
                refreshHomeForFreshness = { refreshGate.await() },
            )
        store.dispatch(SharedHomeShellIntent.SetSelectedTab("home"))
        store.setFreshnessScope(serverId = "server-1", visible = true)
        runCurrent()
        assertFalse(store.homeCatchUpInFlight.value)

        store.requestSilentPull()
        runCurrent()
        assertTrue(store.homeCatchUpInFlight.value, "homeCatchUpInFlight must stay true while refresh awaits network")

        refreshGate.complete(true)
        runCurrent()
        assertFalse(store.homeCatchUpInFlight.value, "homeCatchUpInFlight must clear once the suspended refresh settles")
        store.clear()
    }
}
