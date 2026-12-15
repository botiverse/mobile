package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.DataResult
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.PRO_SEAT_ADD_FEATURE_FLAG_KEY
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.RaftProcessForegroundGate
import build.raft.app.data.SEAT_JOIN_BLOCKS_POLL_MS
import build.raft.app.data.SeatJoinBlocksDataSource
import build.raft.app.data.SeatJoinBlocksResponse
import build.raft.app.data.ServerFeatureFlagDiagnosticOverride
import build.raft.app.data.ServerSystemAttentionSnapshot
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedSeatJoinBlocksStore
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.SharedUsageLimitAttentionStore
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.USAGE_LIMIT_ATTENTION_POLL_MS
import build.raft.app.data.UsageLimitAttentionDataSource
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadOfflineStandInRetryBackoffEffect
import build.raft.app.thread.offlineRecoveryRetryDelayMs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies background quiescence for Compose polling/retry loops:
 * - [rememberHomeUsageLimitAttention] (60s poll)
 * - [rememberHomeSeatJoinBlocks] (300s poll)
 * - [ThreadOfflineStandInRetryBackoffEffect] (10s..60s offline stand-in retry backoff)
 *
 * None of these may fire periodic polls or backoff retries while the lifecycle is [Lifecycle.State.CREATED]
 * or [RaftProcessForegroundGate.foreground] is false, and all must resume cleanly once STARTED + foreground.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackgroundTimersQuiescenceUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class TestLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = initialState }
        override val lifecycle: Lifecycle get() = registry
    }

    @BeforeTest
    fun resetForegroundGate() {
        RaftProcessForegroundGate.update(true)
    }

    @AfterTest
    fun restoreForegroundGate() {
        RaftProcessForegroundGate.update(true)
    }

    private fun ownerHomeContent(serverId: String = "srv-bg-1"): SharedHomeContentState.Content {
        val session =
            StoredAuthSession(
                user = StoredAuthUser(id = "user-1", email = "user@raft.test", displayName = "Artin"),
                accessToken = "token",
                refreshToken = "refresh",
                selectedServerId = serverId,
                servers = listOf(StoredAuthServer(id = serverId, name = "Acme", role = "owner")),
            )
        val snapshot =
            HomeSnapshot(
                server = ServerSummary(id = ServerId(serverId), name = "Acme", role = "owner"),
                currentMember = MemberProfile(MemberId("user-1"), "Artin", "artin", MemberKind.Human),
                channels = emptyList(),
                directMessages = emptyList(),
                unreadTotal = 0,
            )
        return SharedHomeContentState.Content(snapshot = snapshot, session = session)
    }

    @Test
    fun usageLimitAttentionPollStaysIdleWhileCreatedOrBackgroundedAndResumesOnStart() =
        runRobolectricComposeUiTest {
            var listCalls = 0
            val dataSource =
                object : UsageLimitAttentionDataSource {
                    override suspend fun list(serverId: ServerId): DataResult<ServerSystemAttentionSnapshot> {
                        listCalls += 1
                        return DataResult.Content(
                            ServerSystemAttentionSnapshot(
                                generatedAt = "2026-12-15T00:00:00Z",
                                unseenCount = 0,
                                notifications = emptyList(),
                            )
                        )
                    }

                    override suspend fun markSeen(serverId: ServerId, incidentId: String) = DataResult.Content(Unit)
                    override suspend fun dismiss(serverId: ServerId, incidentId: String) = DataResult.Content(Unit)
                }
            val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val store = SharedUsageLimitAttentionStore(dataSource = dataSource, scope = storeScope)
            val owner = TestLifecycleOwner(Lifecycle.State.CREATED)
            val content = ownerHomeContent()
            mainClock.autoAdvance = false

            try {
                setContent {
                    RaftDesignSystemTheme {
                        CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                            rememberHomeUsageLimitAttention(
                                store = store,
                                content = content,
                                active = true,
                            )
                        }
                    }
                }
                mainClock.advanceTimeByFrame()
                val afterMountCalls = listCalls

                // While CREATED (ON_STOP), 3x poll intervals trigger zero polls.
                mainClock.advanceTimeBy(USAGE_LIMIT_ATTENTION_POLL_MS * 3 + 1_000L)
                assertEquals(afterMountCalls, listCalls, "usage-limit poll must not fire while CREATED")

                // Even if STARTED, process background gate suppresses polling.
                RaftProcessForegroundGate.update(false)
                runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
                mainClock.advanceTimeByFrame()
                mainClock.advanceTimeBy(USAGE_LIMIT_ATTENTION_POLL_MS * 3 + 1_000L)
                assertEquals(afterMountCalls, listCalls, "usage-limit poll must not fire while process backgrounded")

                // Returning to foreground + STARTED resumes periodic polling cleanly.
                RaftProcessForegroundGate.update(true)
                mainClock.advanceTimeByFrame()
                mainClock.advanceTimeBy(USAGE_LIMIT_ATTENTION_POLL_MS + 1_000L)
                assertEquals(afterMountCalls + 1, listCalls, "usage-limit poll resumes when STARTED and foreground")

                // Going back to CREATED stops further polling immediately.
                runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
                mainClock.advanceTimeByFrame()
                mainClock.advanceTimeBy(USAGE_LIMIT_ATTENTION_POLL_MS * 3 + 1_000L)
                assertEquals(afterMountCalls + 1, listCalls, "usage-limit poll pauses again on ON_STOP")
            } finally {
                storeScope.cancel()
            }
        }

    @Test
    fun seatJoinBlocksPollStaysIdleWhileCreatedOrBackgroundedAndResumesOnStart() =
        runRobolectricComposeUiTest {
            var listCalls = 0
            val dataSource =
                object : SeatJoinBlocksDataSource {
                    override suspend fun list(serverId: ServerId): DataResult<SeatJoinBlocksResponse> {
                        listCalls += 1
                        return DataResult.Content(SeatJoinBlocksResponse(blocks = emptyList(), usage = null))
                    }
                }
            val featureFlags =
                SharedServerFeatureFlags(
                    api =
                        object : RaftFeatureFlagsApi {
                            override suspend fun evaluate(serverId: ServerId, keys: List<String>) =
                                HomeNetworkResponse(code = 200, bodyText = """{"evaluations":[]}""")
                        },
                    diagnosticOverride =
                        ServerFeatureFlagDiagnosticOverride { _, key, _ -> key == PRO_SEAT_ADD_FEATURE_FLAG_KEY },
                )
            val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val store = SharedSeatJoinBlocksStore(dataSource = dataSource, scope = storeScope)
            val owner = TestLifecycleOwner(Lifecycle.State.CREATED)
            val content = ownerHomeContent()
            mainClock.autoAdvance = false

            try {
                setContent {
                    RaftDesignSystemTheme {
                        CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                            rememberHomeSeatJoinBlocks(
                                store = store,
                                serverFeatureFlags = featureFlags,
                                content = content,
                                active = true,
                            )
                        }
                    }
                }
                mainClock.advanceTimeByFrame()
                val afterMountCalls = listCalls

                // While CREATED (ON_STOP), 2x 5-minute poll intervals trigger zero polls.
                mainClock.advanceTimeBy(SEAT_JOIN_BLOCKS_POLL_MS * 2 + 1_000L)
                assertEquals(afterMountCalls, listCalls, "seat-join-blocks poll must not fire while CREATED")

                // Even if STARTED, process background gate suppresses polling.
                RaftProcessForegroundGate.update(false)
                runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
                mainClock.advanceTimeByFrame()
                mainClock.advanceTimeBy(SEAT_JOIN_BLOCKS_POLL_MS * 2 + 1_000L)
                assertEquals(afterMountCalls, listCalls, "seat-join-blocks poll must not fire while process backgrounded")

                // Returning to foreground + STARTED resumes periodic polling cleanly.
                RaftProcessForegroundGate.update(true)
                mainClock.advanceTimeByFrame()
                mainClock.advanceTimeBy(SEAT_JOIN_BLOCKS_POLL_MS + 1_000L)
                assertEquals(afterMountCalls + 1, listCalls, "seat-join-blocks poll resumes when STARTED and foreground")

                // Going back to CREATED stops further polling immediately.
                runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
                mainClock.advanceTimeByFrame()
                mainClock.advanceTimeBy(SEAT_JOIN_BLOCKS_POLL_MS * 2 + 1_000L)
                assertEquals(afterMountCalls + 1, listCalls, "seat-join-blocks poll pauses again on ON_STOP")
            } finally {
                storeScope.cancel()
            }
        }

    @Test
    fun threadOfflineStandInRetryBackoffPausesWhileCreatedOrBackgroundedAndResumesOnStart() =
        runRobolectricComposeUiTest {
            val owner = TestLifecycleOwner(Lifecycle.State.CREATED)
            val failedPayload =
                RaftThreadScreenPayload(
                    status = "ready",
                    durableLastKnown = true,
                    mainLoadFailed = true,
                )
            val refreshReasons = mutableListOf<String>()
            val ownerKey = Any()
            mainClock.autoAdvance = false

            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    ThreadOfflineStandInRetryBackoffEffect(
                        ownerKey = ownerKey,
                        payload = failedPayload,
                        active = true,
                        readCurrentPayload = { failedPayload },
                        onRefresh = { reason, _ -> refreshReasons += reason },
                    )
                }
            }
            mainClock.advanceTimeByFrame()

            // While CREATED, advancing well past backoff triggers zero retries.
            mainClock.advanceTimeBy(offlineRecoveryRetryDelayMs(0) * 4)
            assertEquals(emptyList(), refreshReasons, "offline retry backoff must stay idle while CREATED")

            // While STARTED but process backgrounded, still zero retries.
            RaftProcessForegroundGate.update(false)
            runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy(offlineRecoveryRetryDelayMs(0) * 4)
            assertEquals(emptyList(), refreshReasons, "offline retry backoff must stay idle while process backgrounded")

            // Returning to foreground fires the first backoff retry cleanly.
            RaftProcessForegroundGate.update(true)
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy(offlineRecoveryRetryDelayMs(0) + 100L)
            assertEquals(listOf("retry_backoff_1"), refreshReasons)

            // Returning to CREATED cancels the next scheduled backoff retry cleanly.
            runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy(offlineRecoveryRetryDelayMs(1) * 4)
            assertEquals(listOf("retry_backoff_1"), refreshReasons, "offline retry backoff must pause again on ON_STOP")

            // Returning to STARTED resumes the second retry attempt.
            runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy(offlineRecoveryRetryDelayMs(1) + 100L)
            assertEquals(listOf("retry_backoff_1", "retry_backoff_2"), refreshReasons)
        }
}
