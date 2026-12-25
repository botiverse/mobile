package build.raft.app.data

import build.raft.app.RaftColor
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.members.isMembersWorkingCountAgent
import build.raft.app.model.AgentAttention
import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHold
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentMigrationUpdated
import build.raft.app.model.AgentReadiness
import build.raft.app.model.AgentReadinessFact
import build.raft.app.model.AgentSpawnFailure
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.toRaftAgentStatusIndicatorState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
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
 * Unit tests for `#wg-mobile-sync:#606` (`botiverse/slock#19915` + `#19917`):
 * - REST `moving` parsing on `/agents` and `/agents/:id`, plus realtime `agent:migration-updated`.
 * - [AgentMovingTracker] revision ordering, older-move late-event guard, unknown-ref end settle,
 *   and in-flight list reconciliation (`withMovesSince`).
 * - [isAgentMovingDisplay] precedence (working/thinking/error/workers/blocked/attention/holds/paused-wakes win).
 * - [AgentMigrationReadHub] ref-counted single poll loop, resting-read re-ask on join, billing upgrade, and nudge.
 * - [SharedServerMembersStore] integration and Members working count exclusion.
 */
class AgentMovingStateTest {
    private val serverId = ServerId("srv-1")
    private val agentId = MemberId("agent-1")

    @Test
    fun parsesMovingOnAgentsListAndDetailAndRealtimeEvent() {
        val listMembers =
            assertNotNull(
                parseSharedSettingsAgentsAsMembers(
                    """
                    [
                      {"id":"agent-moving","name":"m1","status":"active","moving":true,"serverId":"srv-1"},
                      {"id":"agent-idle","name":"m2","status":"active","moving":false,"serverId":"srv-1"},
                      {"id":"agent-absent","name":"m3","status":"active","serverId":"srv-1"}
                    ]
                    """.trimIndent(),
                ),
            )
        assertTrue(listMembers.first { it.id.value == "agent-moving" }.agentMoving)
        assertFalse(listMembers.first { it.id.value == "agent-idle" }.agentMoving)
        assertFalse(listMembers.first { it.id.value == "agent-absent" }.agentMoving)

        assertEquals(true, parseAgentMovingFromDetailBody("""{"id":"agent-1","name":"m1","moving":true}""", expectedAgentId = "agent-1"))
        assertNull(parseAgentMovingFromDetailBody("""{"id":"agent-other","name":"m1","moving":true}""", expectedAgentId = "agent-1"))
        assertEquals(false, parseAgentMovingFromDetailBody("""{"id":"agent-1","name":"m1","moving":false}"""))
        assertEquals(false, parseAgentMovingFromDetailBody("""{"id":"agent-1","name":"m1"}"""))
        assertNull(parseAgentMovingFromDetailBody("""{"name":"no-id","moving":true}"""))
        assertNull(parseAgentMovingFromDetailBody("not-json"))

        val mapper = RealtimeEventMapper()
        assertEquals("agent:migration-updated", RealtimeSocketEvents.AgentMigrationUpdated)
        assertTrue(RealtimeSocketEvents.AgentMigrationUpdated in RealtimeSocketEvents.ServerWireEvents)
        val mapped =
            mapper.map(
                RealtimeSocketEvents.AgentMigrationUpdated,
                """{"agentId":"agent-1","migrationRef":"mig_1","revision":4,"state":"in_transit"}""",
            )
        assertEquals(
            AgentMigrationUpdated(
                agentId = MemberId("agent-1"),
                migrationRef = "mig_1",
                revision = 4,
                state = "in_transit",
            ),
            mapped,
        )
        assertNull(
            mapper.map(
                RealtimeSocketEvents.AgentMigrationUpdated,
                """{"agentId":"","migrationRef":"mig_1","revision":1,"state":"in_transit"}""",
            ),
        )
        assertNull(
            mapper.map(
                RealtimeSocketEvents.AgentMigrationUpdated,
                """{"agentId":"agent-1","migrationRef":"mig_1","revision":0,"state":"in_transit"}""",
            ),
        )
    }

    @Test
    fun migrationStateClassificationMatchesServerContract() {
        for (moving in listOf("provisioning", "prep", "ready", "in_transit", "arriving", "starting")) {
            assertTrue(isKnownAgentMigrationState(moving), moving)
            assertTrue(isMovingMigrationState(moving), moving)
        }
        for (notMoving in listOf(
            "cancel_requested_pre_flip",
            "cancel_requested_post_flip",
            "canceled_pre_flip",
            "canceled_post_flip",
            "completed",
            "aborted",
            "failed",
        )) {
            assertTrue(isKnownAgentMigrationState(notMoving), notMoving)
            assertFalse(isMovingMigrationState(notMoving), notMoving)
        }
        assertFalse(isKnownAgentMigrationState("future_unknown_state"))
        assertFalse(isMovingMigrationState("future_unknown_state"))
    }

    @Test
    fun trackerEnforcesRevisionsOlderMoveLateEndGuardAndUnknownRefSettle() {
        val tracker = AgentMovingTracker()
        val start1 = AgentMigrationUpdated(agentId, "mig_1", revision = 2, state = "in_transit")
        assertEquals(AgentMoveEventDecision("srv-1", "agent-1", true), tracker.takeMoveEvent("srv-1", start1))

        // Lower revision for same ref is ignored.
        val stale1 = AgentMigrationUpdated(agentId, "mig_1", revision = 1, state = "completed")
        assertNull(tracker.takeMoveEvent("srv-1", stale1))

        // Newer move starts: marks mig_1 non-moving so a late terminal event for mig_1 never ends mig_2.
        val start2 = AgentMigrationUpdated(agentId, "mig_2", revision = 1, state = "provisioning")
        assertEquals(AgentMoveEventDecision("srv-1", "agent-1", true), tracker.takeMoveEvent("srv-1", start2))
        val lateEnd1 = AgentMigrationUpdated(agentId, "mig_1", revision = 5, state = "failed")
        assertNull(tracker.takeMoveEvent("srv-1", lateEnd1))

        // Completing the active ref ends the move cleanly.
        val end2 = AgentMigrationUpdated(agentId, "mig_2", revision = 4, state = "completed")
        assertEquals(AgentMoveEventDecision("srv-1", "agent-1", false), tracker.takeMoveEvent("srv-1", end2))

        // Ending a ref this session never saw returns moving=null until settled by GET /agents/:id.
        val tracker2 = AgentMovingTracker()
        val unknownEnd = AgentMigrationUpdated(agentId, "mig_unknown", revision = 3, state = "completed")
        assertEquals(AgentMoveEventDecision("srv-1", "agent-1", null), tracker2.takeMoveEvent("srv-1", unknownEnd))
        val sinceEnd = tracker2.moveEventsSoFar()
        tracker2.settleMove("srv-1", "agent-1", moving = false, since = sinceEnd)
        val agentMember = MemberProfile(id = agentId, displayName = "Ruby", handle = "ruby", kind = MemberKind.Agent, agentMoving = true)
        assertFalse(tracker2.withMoveSince("srv-1", agentMember, since = 0L).agentMoving)

        // If a new move starts while the unknown-ref settle read is in flight, settleMove must not clobber it.
        val tracker3 = AgentMovingTracker()
        assertEquals(AgentMoveEventDecision("srv-1", "agent-1", null), tracker3.takeMoveEvent("srv-1", unknownEnd))
        val sinceBeforeNewMove = tracker3.moveEventsSoFar()
        assertEquals(AgentMoveEventDecision("srv-1", "agent-1", true), tracker3.takeMoveEvent("srv-1", start2))
        tracker3.settleMove("srv-1", "agent-1", moving = false, since = sinceBeforeNewMove)
        assertTrue(tracker3.withMoveSince("srv-1", agentMember.copy(agentMoving = false), since = sinceBeforeNewMove).agentMoving)
    }

    @Test
    fun inFlightListDoesNotUndoNewerMoveEventWhileLaterListIsBelieved() {
        val tracker = AgentMovingTracker()
        val sinceInFlight = tracker.moveEventsSoFar()
        tracker.takeMoveEvent("srv-1", AgentMigrationUpdated(agentId, "mig_1", revision = 1, state = "in_transit"))
        val afterEvent = tracker.moveEventsSoFar()

        val staleList = listOf(MemberProfile(id = agentId, displayName = "Ruby", handle = "ruby", kind = MemberKind.Agent, agentMoving = false))
        assertTrue(tracker.withMovesSince("srv-1", staleList, since = sinceInFlight).single().agentMoving)
        // A list started AFTER the event is believed (recovers from a lost end push).
        assertFalse(tracker.withMovesSince("srv-1", staleList, since = afterEvent).single().agentMoving)
    }

    @Test
    fun movingDisplayPrecedenceRespectsWorkingBlockedAttentionHoldsAndPausedWakes() {
        fun display(
            agentMoving: Boolean = true,
            status: AgentStatus? = AgentStatus.Online,
            external: Boolean = false,
            appBot: Boolean = false,
            deleted: Boolean = false,
            paused: Boolean = false,
            blocked: AgentBlockedState? = null,
            attention: AgentAttention? = null,
            detailKind: String? = null,
            runningWorkers: Int? = null,
            deliveryHold: AgentDeliveryHold? = null,
            credentialHold: AgentCredentialHoldReason? = null,
            raftCredentialRefused: Boolean = false,
            runtimeSignInNeeded: Boolean = false,
            heldByOfflineComputer: Boolean = false,
        ): Boolean =
            isAgentMovingDisplay(
                agentMoving = agentMoving,
                status = status,
                external = external,
                appBot = appBot,
                deleted = deleted,
                paused = paused,
                blocked = blocked,
                attention = attention,
                detailKind = detailKind,
                runningWorkers = runningWorkers,
                deliveryHold = deliveryHold,
                credentialHold = credentialHold,
                raftCredentialRefused = raftCredentialRefused,
                runtimeSignInNeeded = runtimeSignInNeeded,
                heldByOfflineComputer = heldByOfflineComputer,
            )

        assertTrue(display(status = AgentStatus.Online))
        assertTrue(display(status = AgentStatus.Idle))
        assertTrue(display(status = AgentStatus.Offline))
        assertTrue(display(status = AgentStatus.Disconnected))
        assertTrue(display(status = null))

        // Two-pass move copies ahead while agent still works or errors: activity wins.
        assertFalse(display(status = AgentStatus.Working))
        assertFalse(display(status = AgentStatus.Thinking))
        assertFalse(display(status = AgentStatus.Error))
        assertFalse(display(runningWorkers = 2))

        // Paused wakes keep their own offline words and Retry.
        assertFalse(display(status = AgentStatus.Offline, detailKind = AgentActivityDetailKindWakeCrashLoopBlocked))
        assertFalse(display(status = AgentStatus.Offline, detailKind = AgentActivityDetailKindTerminalFailurePaused))

        // Blocked / offline Computer / attention / sign-in / holds / external / app bot / paused / deleted win.
        assertFalse(display(blocked = AgentBlockedState.ComputerAccessRevoked))
        assertFalse(display(heldByOfflineComputer = true))
        assertFalse(display(attention = AgentAttention.StartFailure(AgentSpawnFailure(reason = "model_unsupported", autoRestartPaused = true))))
        assertFalse(display(runtimeSignInNeeded = true))
        assertFalse(display(deliveryHold = AgentDeliveryHold(reason = AgentDeliveryHoldReason.ProviderLimit, since = 1_000L)))
        assertFalse(display(credentialHold = AgentCredentialHoldReason.UserReauth))
        assertFalse(display(raftCredentialRefused = true))
        assertFalse(display(external = true))
        assertFalse(display(appBot = true))
        assertFalse(display(paused = true))
        assertFalse(display(deleted = true))
        assertFalse(display(agentMoving = false))
    }

    @Test
    fun readHubSharesOneLoopRefreshesRestingOnJoinAndUpgradesBillingCheck() =
        runTest {
            var statusCalls = 0
            var billingCalls = 0
            var failNextStatus = false
            var stateToReturn = "in_transit"
            val fakeSource =
                object : AgentMigrationDataSource {
                    override suspend fun migrationStatus(agentId: MemberId, priority: DataRequestPriority): DataResult<AgentMigrationStatusSnapshot> {
                        statusCalls += 1
                        if (failNextStatus) {
                            failNextStatus = false
                            return DataResult.Error(ScreenError("http_404", httpStatus = 404))
                        }
                        return DataResult.Content(
                            AgentMigrationStatusSnapshot(
                                AgentMigrationNotice(
                                    agentId = agentId.value,
                                    migrationRef = "mig_1",
                                    state = stateToReturn,
                                    revision = 1,
                                    transferProgress = AgentMigrationTransferProgress(receivedBytes = 43, totalBytes = 100),
                                ),
                            ),
                        )
                    }

                    override suspend fun startMigration(
                        agentId: MemberId,
                        target: AgentMigrationTarget,
                        preflightOverride: Boolean,
                        leaveOut: List<String>,
                    ): DataResult<AgentMigrationStartResult> = DataResult.Error(ScreenError("unused"))

                    override suspend fun cancelMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int) =
                        DataResult.Content(Unit)

                    override suspend fun confirmHostedMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int) =
                        DataResult.Content(Unit)

                    override suspend fun dismissMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int) =
                        DataResult.Content(Unit)

                    override suspend fun billingPlan(): DataResult<RaftBillingPlanSnapshot> {
                        billingCalls += 1
                        return DataResult.Content(RaftBillingPlanSnapshot(plan = "pro"))
                    }
                }
            val hub = AgentMigrationReadHub(dataSourceFactory = { fakeSource }, scope = backgroundScope)

            // First watcher (DM header, checkPlan=false) starts ONE loop.
            val lease1 = hub.acquire(serverId, agentId, checkPlan = false)
            runCurrent()
            assertEquals(1, statusCalls)
            assertEquals(0, billingCalls)

            // Second watcher (profile, checkPlan=true) reuses the exact same store and upgrades billing check.
            val lease2 = hub.acquire(serverId, agentId, checkPlan = true)
            runCurrent()
            assertTrue(lease1.store === lease2.store)
            assertEquals(1, statusCalls, "active poll loop is shared without duplicate immediate read")
            assertEquals(1, billingCalls)

            // Releasing first watcher keeps poll loop running.
            lease1.release()
            advanceTimeBy(AgentMigrationStore.AGENT_MIGRATION_POLL_MS)
            runCurrent()
            assertEquals(2, statusCalls)

            // Realtime nudge triggers immediate refresh on shared watcher.
            hub.onMigrationUpdated(serverId, agentId)
            runCurrent()
            assertEquals(3, statusCalls)

            // Release last watcher stops polling.
            lease2.release()
            advanceTimeBy(AgentMigrationStore.AGENT_MIGRATION_POLL_MS * 3)
            runCurrent()
            assertEquals(3, statusCalls)

            // Joining a resting (refused/errored) shared watcher asks again immediately (slock#19917).
            failNextStatus = true
            val erroredLease = hub.acquire(serverId, agentId, checkPlan = false)
            runCurrent()
            assertEquals(4, statusCalls)
            assertNotNull(erroredLease.store.state.value.statusError)
            val joiningLease = hub.acquire(serverId, agentId, checkPlan = false)
            runCurrent()
            assertEquals(5, statusCalls, "joining a resting errored watcher re-asks immediately")
            assertNull(joiningLease.store.state.value.statusError)
            assertEquals("in_transit", joiningLease.store.state.value.notice?.state)
            erroredLease.release()
            joiningLease.release()
        }

    @Test
    fun membersStoreSuppressesLikelyOnlineAndExcludesMovingFromWorkingCount() =
        runBlocking {
            val registry = ProcessMemberPresenceRegistry()
            val tracker = AgentMovingTracker()
            val members =
                listOf(
                    MemberProfile(
                        id = agentId,
                        displayName = "Ruby",
                        handle = "ruby",
                        kind = MemberKind.Agent,
                        agentLifecycleStatus = "active",
                        agentMoving = true,
                    ),
                )
            val repository =
                object : MemberRepository by PresenceNoopMemberRepository {
                    override suspend fun getMembers(priority: DataRequestPriority, serverId: ServerId): DataResult<MemberSnapshot> =
                        DataResult.Content(MemberSnapshot(ServerSummary(serverId, "Raft"), members))
                }
            val store = SharedServerMembersStore(repository, presenceRegistry = registry, movingTracker = tracker)
            store.refreshMembers(serverId, force = true, reason = "test")

            val status = assertNotNull(store.currentMemberStatus(serverId, agentId.value))
            assertTrue(status.moving)
            assertFalse(status.likelyOnline, "moving suppresses Likely online")
            val indicator = status.toRaftAgentStatusIndicatorState()
            assertTrue(indicator.moving)
            assertEquals(RaftColor.BrandYellow, indicator.color)
            assertFalse(isMembersWorkingCountAgent(indicator, nowMs = 1_000L), "moving is never counted as working")

            // When the agent starts working during a two-pass move, Working takes precedence over Moving.
            val owner = ProcessServerMembersOwner("local", "local", serverId.value)
            val transport = ProcessPresenceTransportEpoch("family-1", 1L)
            registry.rebaselineTransport(owner, registry.writeGeneration, transport)
            registry.apply(
                owner = owner,
                event =
                    MemberPresenceUpdated(
                        memberId = agentId,
                        presence = AgentStatus.Working.presence,
                        kind = MemberKind.Agent,
                        agentStatus = AgentStatus.Working,
                        statusLabel = "Running tests",
                        serverSeq = null,
                    ),
                writeGeneration = registry.writeGeneration,
                transport = transport,
            )
            val workingStatus = assertNotNull(store.currentMemberStatus(serverId, agentId.value))
            assertFalse(workingStatus.moving, "working wins over moving during two-pass move")
            assertTrue(workingStatus.agentMoving, "raw agentMoving flag stays preserved")
            val workingIndicator = workingStatus.toRaftAgentStatusIndicatorState()
            assertFalse(workingIndicator.moving)
            assertTrue(isMembersWorkingCountAgent(workingIndicator, nowMs = 1_000L))

            // Realtime end clears moving.
            store.applyAgentMovingFlag(serverId, agentId, moving = false)
            registry.apply(
                owner = owner,
                event =
                    MemberPresenceUpdated(
                        memberId = agentId,
                        presence = AgentStatus.Online.presence,
                        kind = MemberKind.Agent,
                        agentStatus = AgentStatus.Online,
                        statusLabel = AgentStatus.Online.label,
                        serverSeq = null,
                    ),
                writeGeneration = registry.writeGeneration,
                transport = transport,
            )
            val settled = assertNotNull(store.currentMemberStatus(serverId, agentId.value))
            assertFalse(settled.moving)
            assertFalse(settled.agentMoving)
        }

    @Test
    fun offlineComputerAndExpiredUntilDeliveryHoldBeatMovingAndIncrementalSyncPreservesNewerMove() =
        runBlocking {
            val registry = ProcessMemberPresenceRegistry()
            val tracker = AgentMovingTracker()
            val computerOfflineReadiness =
                AgentReadiness(
                    state = "blocked",
                    primary = AgentReadinessFact(code = "computer_offline"),
                )
            val pastUntilHold =
                AgentDeliveryHold(
                    reason = AgentDeliveryHoldReason.ProviderLimit,
                    since = 1_000L,
                    untilMs = 2_000L, // Past wall-clock time; server hold stays authoritative (slock #18636).
                )
            val agentOfflineComputer =
                MemberProfile(
                    id = MemberId("agent-offline-comp"),
                    displayName = "Alpha",
                    handle = "alpha",
                    kind = MemberKind.Agent,
                    agentLifecycleStatus = "active",
                    agentReadiness = computerOfflineReadiness,
                    agentMoving = true,
                )
            val agentHeldOnline =
                MemberProfile(
                    id = MemberId("agent-held"),
                    displayName = "Beta",
                    handle = "beta",
                    kind = MemberKind.Agent,
                    agentStatus = AgentStatus.Online,
                    agentDeliveryHold = pastUntilHold,
                    agentMoving = true,
                )
            val agentSyncTarget =
                MemberProfile(
                    id = agentId,
                    displayName = "Ruby",
                    handle = "ruby",
                    kind = MemberKind.Agent,
                    agentLifecycleStatus = "active",
                    agentMoving = false,
                )
            val repository =
                object : MemberRepository by PresenceNoopMemberRepository {
                    override suspend fun getMembers(priority: DataRequestPriority, serverId: ServerId): DataResult<MemberSnapshot> =
                        DataResult.Content(
                            MemberSnapshot(
                                ServerSummary(serverId, "Raft"),
                                listOf(agentOfflineComputer, agentHeldOnline, agentSyncTarget),
                            ),
                        )
                }
            val store = SharedServerMembersStore(repository, presenceRegistry = registry, movingTracker = tracker)
            store.refreshMembers(serverId, force = true, reason = "test")

            // Computer offline readiness takes precedence over moving.
            val offlineComputerStatus = assertNotNull(store.currentMemberStatus(serverId, "agent-offline-comp"))
            assertFalse(offlineComputerStatus.moving, "computer_offline must beat moving")
            val offlineComputerIndicator = offlineComputerStatus.toRaftAgentStatusIndicatorState()
            assertFalse(offlineComputerIndicator.moving)
            assertFalse(offlineComputerIndicator.label == MovingAgentStatusLabel)

            // Active server deliveryHold (even with past untilMs) takes precedence over moving and never leaks "Moving" label.
            val heldStatus = assertNotNull(store.currentMemberStatus(serverId, "agent-held"))
            assertFalse(heldStatus.moving, "server deliveryHold with past untilMs must beat moving")
            val heldIndicator =
                heldStatus.copy(moving = true, statusLabel = MovingAgentStatusLabel)
                    .toRaftAgentStatusIndicatorState(nowEpochMillis = 9_999_999L)
            assertFalse(heldIndicator.moving, "pre-set moving flag must not suppress active delivery hold")
            assertEquals(RaftColor.AccentOrange, heldIndicator.color)
            assertFalse(heldIndicator.label == MovingAgentStatusLabel, "stale Moving label must be cleared when moving turns false")

            // Incremental /api/sync/changes pull captured BEFORE a move event must not clobber the newer move event.
            val movesBeforeSync = tracker.moveEventsSoFar()
            tracker.takeMoveEvent(serverId.value, AgentMigrationUpdated(agentId, "mig_sync", revision = 1, state = "in_transit"))
            store.applyAgentMovingFlag(serverId, agentId, moving = true)
            assertTrue(assertNotNull(store.currentMemberStatus(serverId, agentId.value)).moving)

            store.applySyncedRosterRows(
                serverId = serverId,
                upserts = listOf(agentSyncTarget.copy(displayName = "Ruby Renamed", agentMoving = false)),
                deletes = emptyList(),
                movesAtRequest = movesBeforeSync,
            )
            val afterStaleSync = assertNotNull(store.currentMemberStatus(serverId, agentId.value))
            assertTrue(afterStaleSync.moving, "in-flight sync row must not undo newer move event")
            assertTrue(afterStaleSync.agentMoving)
        }
}
