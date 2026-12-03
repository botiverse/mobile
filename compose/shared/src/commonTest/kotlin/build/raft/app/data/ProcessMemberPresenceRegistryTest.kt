package build.raft.app.data

import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHold
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentProviderLimitHoldKind
import build.raft.app.model.AgentProviderLimitWindow
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.Presence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProcessMemberPresenceRegistryTest {

    // A fresh registry starts at write generation 0; tests that never clear
    // stamp their writes with it.
    private val GEN0 = 0L

    private val ownerServerA =
        ProcessServerMembersOwner(environmentId = "env-1", accountId = "acct-1", serverId = "server-a")
    private val ownerServerB =
        ProcessServerMembersOwner(environmentId = "env-1", accountId = "acct-1", serverId = "server-b")
    private val ownerOtherAccount =
        ProcessServerMembersOwner(environmentId = "env-1", accountId = "acct-2", serverId = "server-a")

    private fun fact(
        memberId: String = "agent-1",
        presence: Presence = Presence.Active,
        status: AgentStatus? = AgentStatus.Online,
        serverSeq: Long? = null
    ) = MemberPresenceUpdated(
        memberId = MemberId(memberId),
        presence = presence,
        kind = MemberKind.Agent,
        agentStatus = status,
        serverSeq = serverSeq
    )

    @Test
    fun anErrorFramesCodeIsPartOfTheVisibleFact() {
        // Web #13985 activityStateEqual: the same error with another code is a new state.
        val registry = ProcessMemberPresenceRegistry()
        val usage = fact(serverSeq = 1, status = AgentStatus.Error, presence = Presence.Active).copy(errorCode = AgentRuntimeErrorCode.UsageLimit)
        registry.apply(ownerServerA, usage, GEN0)
        assertEquals(AgentRuntimeErrorCode.UsageLimit, registry.factFor(ownerServerA, "agent-1")?.errorCode)
        val auth = usage.copy(serverSeq = 2, errorCode = AgentRuntimeErrorCode.AuthRequired)
        assertEquals(false, auth.hasSameVisibleRegisteredPresenceAs(usage))
        registry.apply(ownerServerA, auth, GEN0)
        assertEquals(AgentRuntimeErrorCode.AuthRequired, registry.factFor(ownerServerA, "agent-1")?.errorCode)
    }

    @Test
    fun seqNeverGoesBackwardsWithinAnOwner() {
        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, fact(serverSeq = 5, presence = Presence.Offline, status = AgentStatus.Offline), GEN0)
        registry.apply(ownerServerA, fact(serverSeq = 3, presence = Presence.Active, status = AgentStatus.Online), GEN0)

        assertEquals(Presence.Offline, registry.factFor(ownerServerA, "agent-1")?.presence)
        assertEquals(5L, registry.factFor(ownerServerA, "agent-1")?.serverSeq)
    }

    @Test
    fun sameVisiblePresenceAdvancesTheSeqWatermark() {
        // QA blocker contract: equal visible presence must still advance the
        // canonical fact/watermark, otherwise an out-of-order older event can
        // pass the >= gate later and roll the status backwards.
        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, fact(serverSeq = 1, status = AgentStatus.Working, presence = Presence.Active), GEN0)
        registry.apply(ownerServerA, fact(serverSeq = 2, status = AgentStatus.Working, presence = Presence.Active), GEN0)

        assertEquals(2L, registry.factFor(ownerServerA, "agent-1")?.serverSeq)
    }

    @Test
    fun outOfOrderOlderDifferentStatusIsRejectedAfterSameVisibleAdvance() {
        // QA regression pin: seq1 online → seq3 online (same visible) →
        // late seq2 offline ⇒ final ONLINE, watermark 3.
        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, fact(serverSeq = 1, status = AgentStatus.Online, presence = Presence.Active), GEN0)
        registry.apply(ownerServerA, fact(serverSeq = 3, status = AgentStatus.Online, presence = Presence.Active), GEN0)
        registry.apply(ownerServerA, fact(serverSeq = 2, status = AgentStatus.Offline, presence = Presence.Offline), GEN0)

        val final = registry.factFor(ownerServerA, "agent-1")
        assertEquals(AgentStatus.Online, final?.agentStatus)
        assertEquals(3L, final?.serverSeq)
    }

    @Test
    fun coarseStateNeverReplacesTheDetailedFrameItCameFromButAStrictlyNewerOneDoes() {
        // agent:activity_state shares agent:activity's serverSeq counter (botiverse/slock 968d102d).
        val registry = ProcessMemberPresenceRegistry()
        val detailed = fact(serverSeq = 10, status = AgentStatus.Thinking).copy(statusLabel = "Planning")
        registry.apply(ownerServerA, detailed, GEN0)

        // The coarse state of that very frame (same seq) and an older one keep the labelled fact.
        registry.apply(ownerServerA, fact(serverSeq = 10, status = AgentStatus.Working).copy(coarseState = true), GEN0)
        registry.apply(ownerServerA, fact(serverSeq = 9, status = AgentStatus.Offline, presence = Presence.Offline).copy(coarseState = true), GEN0)
        assertEquals(detailed, registry.factFor(ownerServerA, "agent-1"))

        // A strictly newer coarse state (the agent is no longer watched in detail) moves the dot.
        registry.apply(ownerServerA, fact(serverSeq = 12, status = AgentStatus.Offline, presence = Presence.Offline).copy(coarseState = true), GEN0)
        val coarse = registry.factFor(ownerServerA, "agent-1")
        assertEquals(AgentStatus.Offline, coarse?.agentStatus)
        assertNull(coarse?.statusLabel)
        assertEquals(12L, coarse?.serverSeq)

        // A detailed frame with the coarse fact's seq still replaces it (it carries more); an older one does not.
        registry.apply(ownerServerA, fact(serverSeq = 11, status = AgentStatus.Working), GEN0)
        assertEquals(12L, registry.factFor(ownerServerA, "agent-1")?.serverSeq)
        val sameSeqDetail = fact(serverSeq = 12, status = AgentStatus.Offline, presence = Presence.Offline).copy(statusLabel = "Stopped")
        registry.apply(ownerServerA, sameSeqDetail, GEN0)
        assertEquals(sameSeqDetail, registry.factFor(ownerServerA, "agent-1"))
    }

    @Test
    fun projectionNeverDisplacesRealtimeFact() {
        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, fact(serverSeq = 7, presence = Presence.Offline, status = AgentStatus.Offline), GEN0)
        registry.applyProjection(
            ownerServerA,
            fact(serverSeq = null, presence = Presence.Active, status = AgentStatus.Working),
            GEN0
        )

        assertEquals(Presence.Offline, registry.factFor(ownerServerA, "agent-1")?.presence)
    }

    // ---- Cindy's isolation matrix (task #136 gates) ----

    @Test
    fun sameMemberIdOnTwoServersNeverCrossOverrides() {
        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, fact(presence = Presence.Offline, status = AgentStatus.Offline, serverSeq = 4), GEN0)
        registry.apply(ownerServerB, fact(presence = Presence.Active, status = AgentStatus.Working, serverSeq = 9), GEN0)

        assertEquals(Presence.Offline, registry.factFor(ownerServerA, "agent-1")?.presence)
        assertEquals(Presence.Active, registry.factFor(ownerServerB, "agent-1")?.presence)
    }

    @Test
    fun accountsAreIsolatedForTheSameServerAndMember()  {
        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, fact(presence = Presence.Offline, status = AgentStatus.Offline), GEN0)
        registry.apply(ownerOtherAccount, fact(presence = Presence.Active, status = AgentStatus.Online), GEN0)

        assertEquals(Presence.Offline, registry.factFor(ownerServerA, "agent-1")?.presence)
        assertEquals(Presence.Active, registry.factFor(ownerOtherAccount, "agent-1")?.presence)
    }

    @Test
    fun clearAtomicallyRetiresTheGenerationAndRejectsHeldWrites() {
        // Post-merge audit blocker on PR #1054: clearAll used to assign empty
        // OUTSIDE the CAS loop, so an apply that lost the race could retry
        // against the cleared map and resurrect a retired fact. Now clear and
        // generation advance are one atomic swap and every apply re-checks
        // the generation INSIDE its CAS attempt.
        val registry = ProcessMemberPresenceRegistry()
        val heldGeneration = registry.writeGeneration
        registry.apply(ownerServerA, fact(serverSeq = 5, status = AgentStatus.Working), heldGeneration)
        assertEquals(AgentStatus.Working, registry.factFor(ownerServerA, "agent-1")?.agentStatus)

        val newGeneration = registry.clearAll(reason = "authenticated")
        assertEquals(heldGeneration + 1L, newGeneration)
        assertEquals(newGeneration, registry.writeGeneration)

        // A held write stamped with the retired generation is rejected even
        // though the partition is empty — no resurrection.
        registry.apply(ownerServerA, fact(serverSeq = 9, status = AgentStatus.Offline), heldGeneration)
        assertNull(registry.factFor(ownerServerA, "agent-1"))
        assertEquals(emptyMap(), registry.factsByOwner)

        // A write stamped with the CURRENT generation lands normally.
        registry.apply(ownerServerA, fact(serverSeq = 1, status = AgentStatus.Online), newGeneration)
        assertEquals(AgentStatus.Online, registry.factFor(ownerServerA, "agent-1")?.agentStatus)
    }

    // ---- task #137(a): seq-less realtime demoted to projection semantics ----

    @Test
    fun seqLessRealtimeNeverDisplacesSeqCarryingFact() {
        // Wire contract: realtime presence always carries serverSeq, so a
        // seq-less realtime event is non-contract (old server / malformed)
        // and must NOT roll a newer seq-carrying fact backwards (the legacy
        // else→true rule allowed exactly that).
        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, fact(serverSeq = 5, presence = Presence.Offline, status = AgentStatus.Offline), GEN0)
        registry.apply(ownerServerA, fact(serverSeq = null, presence = Presence.Active, status = AgentStatus.Working), GEN0)

        val final = registry.factFor(ownerServerA, "agent-1")
        assertEquals(Presence.Offline, final?.presence)
        assertEquals(5L, final?.serverSeq)
    }

    // ---- task #137(b): projection freshness-evidence watermark ----

    @Test
    fun projectionWithOlderEvidenceDoesNotDisplaceNewerEvidence() {
        // Two racing REST snapshots for the same account: the late-arriving
        // STALE one (older server timestamp) must not roll back the fresher
        // projection.
        val registry = ProcessMemberPresenceRegistry()
        registry.applyProjection(
            ownerServerA,
            fact(serverSeq = null, status = AgentStatus.Working),
            GEN0,
            evidenceTimestamp = 200L
        )
        registry.applyProjection(
            ownerServerA,
            fact(serverSeq = null, status = AgentStatus.Offline, presence = Presence.Offline),
            GEN0,
            evidenceTimestamp = 100L
        )

        assertEquals(AgentStatus.Working, registry.factFor(ownerServerA, "agent-1")?.agentStatus)
    }

    @Test
    fun projectionEvidenceSurvivesClearAll() {
        // The watermark is an epoch-millis server timestamp: a stale
        // pre-clear in-flight snapshot landing after an auth transition is
        // still stale for the recurring owner.
        val registry = ProcessMemberPresenceRegistry()
        registry.applyProjection(ownerServerA, fact(status = AgentStatus.Working), GEN0, evidenceTimestamp = 200L)

        val newGeneration = registry.clearAll(reason = "authenticated")
        assertNull(registry.factFor(ownerServerA, "agent-1"))

        registry.applyProjection(
            ownerServerA,
            fact(status = AgentStatus.Offline, presence = Presence.Offline),
            newGeneration,
            evidenceTimestamp = 100L
        )
        assertNull(registry.factFor(ownerServerA, "agent-1"))

        registry.applyProjection(
            ownerServerA,
            fact(status = AgentStatus.Online),
            newGeneration,
            evidenceTimestamp = 300L
        )
        assertEquals(AgentStatus.Online, registry.factFor(ownerServerA, "agent-1")?.agentStatus)
    }

    @Test
    fun theHeldReasonIsVisibleStateAndSurvivesAnAgentSeenMerge() {
        // botiverse/slock #13276: `credentialHold` rides the idle frame; a frame without it drops it,
        // agent:seen (no activity) keeps it.
        val held =
            fact(serverSeq = 4).copy(statusLabel = "held notice", detailKind = "idle", credentialHold = AgentCredentialHoldReason.Billing)
        val released = held.copy(serverSeq = 5, credentialHold = null)
        assertFalse(released.hasSameVisibleRegisteredPresenceAs(held), "a dropped reason is a visible change")

        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, held, GEN0)
        registry.apply(
            ownerServerA,
            MemberPresenceUpdated(
                memberId = MemberId("agent-1"),
                presence = Presence.Active,
                kind = MemberKind.Agent,
                lastSeenAt = "2026-11-11T00:00:00.000Z"
            ),
            GEN0
        )
        assertEquals(AgentCredentialHoldReason.Billing, registry.factFor(ownerServerA, "agent-1")?.credentialHold)
        registry.apply(ownerServerA, released.copy(serverSeq = 6), GEN0)
        assertNull(registry.factFor(ownerServerA, "agent-1")?.credentialHold)
    }

    @Test
    fun deliveryHoldIsVisibleStateIgnoresSinceAndUpdatesViaCoarseFrames() {
        // botiverse/slock #16333: `deliveryHold` rides any frame (including coarse agent:activity_state),
        // ignores `since` in visible equality, survives `agent:seen`, and clears when absent.
        val quota =
            AgentDeliveryHold(
                reason = AgentDeliveryHoldReason.ProviderLimit,
                providerLimitDetail = AgentProviderLimitHoldKind.QuotaExhausted,
                untilMs = 10_000L,
                since = 1_000L,
            )
        val held = fact(status = AgentStatus.Working, serverSeq = 4).copy(deliveryHold = quota)
        val sameHoldMovedSince = held.copy(serverSeq = 5, deliveryHold = quota.copy(since = 2_000L))
        val differentUntil = held.copy(serverSeq = 6, deliveryHold = quota.copy(untilMs = 20_000L))
        val released = held.copy(serverSeq = 7, deliveryHold = null)

        assertTrue(sameHoldMovedSince.hasSameVisibleRegisteredPresenceAs(held), "re-recording same hold moves since only")
        assertFalse(differentUntil.hasSameVisibleRegisteredPresenceAs(held), "changed untilMs is a visible change")
        assertFalse(released.hasSameVisibleRegisteredPresenceAs(held), "cleared deliveryHold is a visible change")
        val scoped =
            held.copy(
                deliveryHold =
                    quota.copy(
                        model = "Fable",
                        window = AgentProviderLimitWindow.SevenDay,
                        resetsAtMs = 9_500L,
                    )
            )
        assertFalse(scoped.hasSameVisibleRegisteredPresenceAs(held), "adding model/window/resetsAtMs is a visible change")
        assertTrue(
            scoped.copy(deliveryHold = scoped.deliveryHold?.copy(since = 3_000L)).hasSameVisibleRegisteredPresenceAs(scoped),
            "re-recording same scoped hold moves since only",
        )
        assertFalse(
            scoped.copy(deliveryHold = scoped.deliveryHold?.copy(model = "Opus")).hasSameVisibleRegisteredPresenceAs(scoped),
            "changed model is a visible change",
        )
        assertFalse(
            scoped.copy(deliveryHold = scoped.deliveryHold?.copy(window = AgentProviderLimitWindow.FiveHour)).hasSameVisibleRegisteredPresenceAs(scoped),
            "changed window is a visible change",
        )
        assertFalse(
            scoped.copy(deliveryHold = scoped.deliveryHold?.copy(resetsAtMs = 9_600L)).hasSameVisibleRegisteredPresenceAs(scoped),
            "changed resetsAtMs is a visible change",
        )

        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, held, GEN0)
        registry.apply(
            ownerServerA,
            MemberPresenceUpdated(
                memberId = MemberId("agent-1"),
                presence = Presence.Active,
                kind = MemberKind.Agent,
                lastSeenAt = "2026-11-23T09:00:00.000Z"
            ),
            GEN0
        )
        assertEquals(quota, registry.factFor(ownerServerA, "agent-1")?.deliveryHold)

        val coarseRelease =
            MemberPresenceUpdated(
                memberId = MemberId("agent-1"),
                presence = Presence.Active,
                kind = MemberKind.Agent,
                agentStatus = AgentStatus.Working,
                serverSeq = 8L,
                deliveryHold = null,
                coarseState = true,
            )
        registry.apply(ownerServerA, coarseRelease, GEN0)
        assertNull(registry.factFor(ownerServerA, "agent-1")?.deliveryHold, "newer coarse frame without hold clears it")
    }

    @Test
    fun runningWorkersChangesVisiblePresenceSurvivesSeenAndClearsOnCoarseFrame() {
        val idle = fact(status = AgentStatus.Online, serverSeq = 1)
        val twoWorkers = fact(status = AgentStatus.Online, serverSeq = 2).copy(runningWorkers = 2)
        val oneWorker = fact(status = AgentStatus.Online, serverSeq = 3).copy(runningWorkers = 1)
        val cleared = fact(status = AgentStatus.Online, serverSeq = 4).copy(runningWorkers = null)

        assertFalse(twoWorkers.hasSameVisibleRegisteredPresenceAs(idle), "0 -> 2 Workers is a visible change")
        assertFalse(oneWorker.hasSameVisibleRegisteredPresenceAs(twoWorkers), "2 -> 1 Workers is a visible change")
        assertFalse(cleared.hasSameVisibleRegisteredPresenceAs(oneWorker), "1 -> 0 Workers is a visible change")
        assertTrue(
            twoWorkers.copy(serverSeq = 9).hasSameVisibleRegisteredPresenceAs(twoWorkers),
            "same count with newer seq has same visible presence",
        )

        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, twoWorkers, GEN0)
        assertEquals(2, registry.factFor(ownerServerA, "agent-1")?.runningWorkers)

        // agent:seen must not wipe runningWorkers.
        registry.apply(
            ownerServerA,
            MemberPresenceUpdated(
                memberId = MemberId("agent-1"),
                presence = Presence.Active,
                kind = MemberKind.Agent,
                lastSeenAt = "2026-11-25T15:00:00.000Z",
            ),
            GEN0,
        )
        assertEquals(2, registry.factFor(ownerServerA, "agent-1")?.runningWorkers)

        // Newer coarse frame without runningWorkers clears it.
        registry.apply(
            ownerServerA,
            MemberPresenceUpdated(
                memberId = MemberId("agent-1"),
                presence = Presence.Active,
                kind = MemberKind.Agent,
                agentStatus = AgentStatus.Online,
                serverSeq = 5L,
                runningWorkers = null,
                coarseState = true,
            ),
            GEN0,
        )
        assertNull(registry.factFor(ownerServerA, "agent-1")?.runningWorkers)
    }

    @Test
    fun serviceTierChangesVisiblePresenceSurvivesSeenAndClearsOnCoarseFrame() {
        val plain = fact(status = AgentStatus.Online, serverSeq = 1)
        val fallbackTier = fact(status = AgentStatus.Online, serverSeq = 2).copy(serviceTier = "default")
        val fastTier = fact(status = AgentStatus.Online, serverSeq = 3).copy(serviceTier = "priority")
        val cleared = fact(status = AgentStatus.Online, serverSeq = 4).copy(serviceTier = null)

        assertFalse(fallbackTier.hasSameVisibleRegisteredPresenceAs(plain), "absent -> default tier is a visible change")
        assertFalse(fastTier.hasSameVisibleRegisteredPresenceAs(fallbackTier), "default -> priority tier is a visible change")
        assertFalse(cleared.hasSameVisibleRegisteredPresenceAs(fastTier), "priority -> absent tier is a visible change")
        assertTrue(
            fallbackTier.copy(serverSeq = 9).hasSameVisibleRegisteredPresenceAs(fallbackTier),
            "same serviceTier with newer seq has same visible presence",
        )

        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, fallbackTier, GEN0)
        assertEquals("default", registry.factFor(ownerServerA, "agent-1")?.serviceTier)

        // agent:seen must not wipe serviceTier.
        registry.apply(
            ownerServerA,
            MemberPresenceUpdated(
                memberId = MemberId("agent-1"),
                presence = Presence.Active,
                kind = MemberKind.Agent,
                lastSeenAt = "2026-11-26T10:00:00.000Z",
            ),
            GEN0,
        )
        assertEquals("default", registry.factFor(ownerServerA, "agent-1")?.serviceTier)

        // Newer coarse frame without serviceTier clears it.
        registry.apply(
            ownerServerA,
            MemberPresenceUpdated(
                memberId = MemberId("agent-1"),
                presence = Presence.Active,
                kind = MemberKind.Agent,
                agentStatus = AgentStatus.Online,
                serverSeq = 5L,
                serviceTier = null,
                coarseState = true,
            ),
            GEN0,
        )
        assertNull(registry.factFor(ownerServerA, "agent-1")?.serviceTier)
    }

    @Test
    fun appliedReasoningEffortChangesVisiblePresenceSurvivesSeenAndClearsOnCoarseFrame() {
        val plain = fact(status = AgentStatus.Online, serverSeq = 1)
        val highEffort = fact(status = AgentStatus.Online, serverSeq = 2).copy(appliedReasoningEffort = "high")
        val loweredEffort = fact(status = AgentStatus.Online, serverSeq = 3).copy(appliedReasoningEffort = "medium")
        val cleared = fact(status = AgentStatus.Online, serverSeq = 4).copy(appliedReasoningEffort = null)

        assertFalse(highEffort.hasSameVisibleRegisteredPresenceAs(plain), "absent -> high effort is a visible change")
        assertFalse(loweredEffort.hasSameVisibleRegisteredPresenceAs(highEffort), "high -> medium effort is a visible change")
        assertFalse(cleared.hasSameVisibleRegisteredPresenceAs(loweredEffort), "medium -> absent effort is a visible change")
        assertTrue(
            loweredEffort.copy(serverSeq = 9).hasSameVisibleRegisteredPresenceAs(loweredEffort),
            "same appliedReasoningEffort with newer seq has same visible presence",
        )

        val registry = ProcessMemberPresenceRegistry()
        registry.apply(ownerServerA, loweredEffort, GEN0)
        assertEquals("medium", registry.factFor(ownerServerA, "agent-1")?.appliedReasoningEffort)

        // agent:seen must not wipe appliedReasoningEffort.
        registry.apply(
            ownerServerA,
            MemberPresenceUpdated(
                memberId = MemberId("agent-1"),
                presence = Presence.Active,
                kind = MemberKind.Agent,
                lastSeenAt = "2026-12-03T10:00:00.000Z",
            ),
            GEN0,
        )
        assertEquals("medium", registry.factFor(ownerServerA, "agent-1")?.appliedReasoningEffort)

        // Newer coarse frame without appliedReasoningEffort clears it.
        registry.apply(
            ownerServerA,
            MemberPresenceUpdated(
                memberId = MemberId("agent-1"),
                presence = Presence.Active,
                kind = MemberKind.Agent,
                agentStatus = AgentStatus.Online,
                serverSeq = 5L,
                appliedReasoningEffort = null,
                coarseState = true,
            ),
            GEN0,
        )
        assertNull(registry.factFor(ownerServerA, "agent-1")?.appliedReasoningEffort)
    }
}
