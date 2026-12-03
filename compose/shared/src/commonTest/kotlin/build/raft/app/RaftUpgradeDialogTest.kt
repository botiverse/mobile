package build.raft.app

import build.raft.app.data.HiddenHistory
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.PlanUpgradeActionCardType
import build.raft.app.data.SeatRequestPurpose
import build.raft.app.data.SettingsBillingFileUploadQuotaSnapshot
import build.raft.app.data.ThreadActionCard
import build.raft.app.holdsExternalSlot
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberServerRef
import build.raft.app.model.ThreadId
import build.raft.app.resources.*
import build.raft.app.settings.ActionCardEventDismiss
import build.raft.app.settings.ActionCardEventOpen
import build.raft.app.settings.IosBillingPresentation
import build.raft.app.settings.RaftUpgradeCardLaunch
import build.raft.app.settings.RaftUpgradeExternalContext
import build.raft.app.settings.RaftUpgradeGate
import build.raft.app.settings.RaftUpgradeHistoryContext
import build.raft.app.settings.RaftUpgradeMode
import build.raft.app.settings.RaftUpgradeOutcome
import build.raft.app.settings.RaftUpgradeRequest
import build.raft.app.settings.RaftUpgradeSource
import build.raft.app.settings.RaftUpgradeUploadContext
import build.raft.app.settings.RaftUpgradeUploadFile
import build.raft.app.settings.actionCardEventRequestBody
import build.raft.app.settings.externalContextForGate
import build.raft.app.settings.externalSlotChannelsKey
import build.raft.app.settings.externalSlotUpgradeContext
import build.raft.app.settings.historyContextForGate
import build.raft.app.settings.holdsExternalSlot
import build.raft.app.settings.iosBillingPresentation
import build.raft.app.settings.iosExternalPurchaseLinkEnabled
import build.raft.app.settings.raftShouldOpenNativeAskSeatsDialog
import build.raft.app.settings.raftUpgradeCardGate
import build.raft.app.settings.raftUpgradeDoneOnReturn
import build.raft.app.settings.raftUpgradeGateForErrorCode
import build.raft.app.settings.raftUpgradeLinksOut
import build.raft.app.settings.raftUpgradeOutcome
import build.raft.app.settings.raftUpgradeWebUrl
import build.raft.app.settings.resolveUpgradeCardLaunch
import build.raft.app.settings.shouldEmitUpgradeDialogDismissEvent
import build.raft.app.settings.toRaftUpgradeMonthlyUploadContext
import build.raft.app.settings.uploadContextForGate
import build.raft.app.thread.ThreadHistoryPaywallScope
import build.raft.app.thread.threadAttachmentUploadFailureUpgradeGate
import build.raft.app.thread.threadHistoryLimitContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The upgrade dialog's trigger mapping (#proj-mobile #54/#63): which limit opens what, on which plan
 * and platform, and the web page its action opens (web `UpgradeDialog.tsx`, `usePaywallUpgrade`,
 * botiverse/slock staging afa0e4ada5).
 */
class RaftUpgradeDialogTest {
    @Test
    fun aFreeServerGetsTheUpgradeOfferForEveryLimit() {
        RaftUpgradeGate.entries.forEach { gate ->
            assertEquals(
                RaftUpgradeOutcome.Dialog(RaftUpgradeMode.Upgrade),
                raftUpgradeOutcome(gate, plan = "free", linksOut = true),
                gate.wire,
            )
            // An unknown plan counts as Free, like web `!plan || plan === "free"`.
            assertEquals(RaftUpgradeOutcome.Dialog(RaftUpgradeMode.Upgrade), raftUpgradeOutcome(gate, plan = null, linksOut = true))
        }
    }

    @Test
    fun aProServerOutOfSeatsGetsAddSeats() {
        assertEquals(
            RaftUpgradeOutcome.Dialog(RaftUpgradeMode.AddSeats),
            raftUpgradeOutcome(RaftUpgradeGate.SeatLimitInvite, plan = "pro", linksOut = true),
        )
        assertEquals(
            RaftUpgradeOutcome.Dialog(RaftUpgradeMode.AddSeats),
            raftUpgradeOutcome(RaftUpgradeGate.SeatLimitAgentCreate, plan = "pro", linksOut = true),
        )
    }

    @Test
    fun aPaidServerKeepsPlanAndBillingForJointChannelsAndNothingForLimitsProLifts() {
        listOf(
            RaftUpgradeGate.JointChannelFreeCap,
            RaftUpgradeGate.JointChannelHostLimit,
            RaftUpgradeGate.JointChannelOverLimit,
            RaftUpgradeGate.JointChannelReadOnly,
            RaftUpgradeGate.ExternalChannelFreeLimit,
            RaftUpgradeGate.ExternalChannelFrozen,
            RaftUpgradeGate.General,
        ).forEach { gate ->
            assertEquals(RaftUpgradeOutcome.OpenBilling, raftUpgradeOutcome(gate, plan = "pro", linksOut = true), gate.wire)
        }
        listOf(
            RaftUpgradeGate.History30d,
            RaftUpgradeGate.UploadMonthlyQuota,
            RaftUpgradeGate.UploadFileSize,
            RaftUpgradeGate.AgentMigration,
            RaftUpgradeGate.ProTheme,
        ).forEach { gate ->
            assertEquals(RaftUpgradeOutcome.None, raftUpgradeOutcome(gate, plan = "pro", linksOut = true), gate.wire)
        }
    }

    @Test
    fun withoutALinkOutTheLimitIsOnlyStated() {
        // iOS (artin 11-05): no upgrade button and no add-seats entry, only the limit.
        RaftUpgradeGate.entries.forEach { gate ->
            assertEquals(
                RaftUpgradeOutcome.Dialog(RaftUpgradeMode.LimitNotice),
                raftUpgradeOutcome(gate, plan = "free", linksOut = false),
                gate.wire,
            )
        }
        assertEquals(
            RaftUpgradeOutcome.Dialog(RaftUpgradeMode.LimitNotice),
            raftUpgradeOutcome(RaftUpgradeGate.SeatLimitInvite, plan = "pro", linksOut = false),
        )
        assertEquals(RaftUpgradeOutcome.None, raftUpgradeOutcome(RaftUpgradeGate.JointChannelReadOnly, plan = "pro", linksOut = false))
    }

    @Test
    fun iosLinksOutOnlyWithTheExternalPurchaseFlag() {
        assertTrue(raftUpgradeLinksOut(appStoreBillingRules = false, iosLinkEnabled = false))
        assertFalse(raftUpgradeLinksOut(appStoreBillingRules = true, iosLinkEnabled = false))
        assertTrue(raftUpgradeLinksOut(appStoreBillingRules = true, iosLinkEnabled = true))
        // Off by default; on, iOS Billing turns to the web in the system browser as well.
        assertFalse(iosExternalPurchaseLinkEnabled())
        assertEquals(IosBillingPresentation.ViewOnly, iosBillingPresentation())
        assertEquals(IosBillingPresentation.External, iosBillingPresentation(linkEnabled = true))
    }

    @Test
    fun serverErrorCodesMapToTheirGates() {
        assertEquals(RaftUpgradeGate.UploadMonthlyQuota, raftUpgradeGateForErrorCode("FILE_UPLOAD_QUOTA_EXCEEDED"))
        assertEquals(RaftUpgradeGate.UploadMonthlyQuota, raftUpgradeGateForErrorCode("file_upload_quota_exceeded"))
        assertEquals(RaftUpgradeGate.UploadMonthlyQuota, raftUpgradeGateForErrorCode("UPLOAD_QUOTA_EXCEEDED"))
        assertEquals(RaftUpgradeGate.ExternalChannelFrozen, raftUpgradeGateForErrorCode("external_limit_frozen"))
        assertEquals(RaftUpgradeGate.AgentMigration, raftUpgradeGateForErrorCode("MIGRATION_PRO_PLAN_REQUIRED"))
        assertEquals(RaftUpgradeGate.SeatLimitAgentCreate, raftUpgradeGateForErrorCode("agent_limit_reached"))
        assertEquals(RaftUpgradeGate.SeatLimitInvite, raftUpgradeGateForErrorCode("human_seat_limit_reached"))
        // botiverse/slock@44ce160f1 routes/paywallHit.ts: `free_external_limit` is this gate.
        assertEquals(RaftUpgradeGate.ExternalChannelFreeLimit, raftUpgradeGateForErrorCode("free_external_limit"))
        assertNull(raftUpgradeGateForErrorCode("UPLOAD_RATE_LIMITED"))
        assertNull(raftUpgradeGateForErrorCode(null))
        assertEquals(RaftUpgradeGate.UploadMonthlyQuota, threadAttachmentUploadFailureUpgradeGate("FILE_UPLOAD_QUOTA_EXCEEDED"))
        assertEquals(RaftUpgradeGate.ExternalChannelFrozen, threadAttachmentUploadFailureUpgradeGate("external_limit_frozen"))
        assertNull(threadAttachmentUploadFailureUpgradeGate("UPLOAD_FORBIDDEN"))
    }

    @Test
    fun theUpgradeLinkOpensTheWebDialogForTheGate() {
        assertEquals(
            "https://raft.build/s/acme/settings/billing?upgrade=history_30d&upgradeCanceled=1&lang=zh-CN",
            raftUpgradeWebUrl("https://raft.build/", "acme", RaftUpgradeGate.History30d, RaftUpgradeMode.Upgrade, "zh-CN"),
        )
        // A seat limit on Free is the web's `general` offer.
        assertEquals(
            "https://raft.build/s/acme/settings/billing?upgrade=general&upgradeCanceled=1&lang=en",
            raftUpgradeWebUrl("https://raft.build", "acme", RaftUpgradeGate.SeatLimitInvite, RaftUpgradeMode.Upgrade, "en"),
        )
    }

    @Test
    fun comingBackEndsTheDialogOnceTheServerIsPro() {
        assertTrue(raftUpgradeDoneOnReturn(RaftUpgradeMode.Upgrade, "pro"))
        assertFalse(raftUpgradeDoneOnReturn(RaftUpgradeMode.Upgrade, "free"))
        assertFalse(raftUpgradeDoneOnReturn(RaftUpgradeMode.Upgrade, null))
        assertFalse(raftUpgradeDoneOnReturn(RaftUpgradeMode.AddSeats, "pro"))
    }

    @Test
    fun externalSlotContextPairsOnlyWithExternalChannelFreeLimitAndResolvesSingleLiveChannel() {
        val slot = RaftUpgradeExternalContext.Slot("#launch")
        assertEquals(slot, externalContextForGate(RaftUpgradeGate.ExternalChannelFreeLimit, slot))
        assertNull(externalContextForGate(RaftUpgradeGate.ExternalChannelFrozen, slot))
        assertNull(externalContextForGate(RaftUpgradeGate.ExternalChannelFreeLimit, RaftUpgradeExternalContext.Slot(" ")))

        val plain = HomeChannelRow(ThreadId("t0"), ChannelId("c0"), channelType = "channel", name = "general")
        val privateWithExternal =
            HomeChannelRow(ThreadId("t1"), ChannelId("c1"), channelType = "private", name = "launch", hasExternalRelation = true)
        val archivedJoint =
            HomeChannelRow(ThreadId("t2"), ChannelId("c2"), channelType = "joint", kind = ConversationKind.Joint, name = "old", archived = true)
        val activeJoint =
            HomeChannelRow(
                ThreadId("t3"),
                ChannelId("c3"),
                channelType = "joint",
                kind = ConversationKind.Joint,
                name = "partners",
                jointServers = listOf(MemberServerRef(id = "srv-a"), MemberServerRef(id = "srv-b")),
            )

        assertFalse(plain.holdsExternalSlot("srv-a"))
        assertTrue(privateWithExternal.holdsExternalSlot("srv-a"))
        assertFalse(privateWithExternal.holdsExternalSlot(""))
        assertFalse(archivedJoint.holdsExternalSlot("srv-a"))
        assertTrue(activeJoint.holdsExternalSlot("srv-a"))
        assertFalse(activeJoint.holdsExternalSlot(" "))

        // Single live slot channel names it; excluding it or having 2+ returns null.
        assertEquals(
            RaftUpgradeExternalContext.Slot("#launch"),
            externalSlotUpgradeContext(listOf(plain, privateWithExternal, archivedJoint), serverId = "srv-a"),
        )
        assertNull(
            externalSlotUpgradeContext(
                listOf(plain, privateWithExternal, archivedJoint),
                serverId = "srv-a",
                exceptChannelId = "c1",
            )
        )
        assertNull(
            externalSlotUpgradeContext(listOf(privateWithExternal, activeJoint), serverId = "srv-a")
        )
        assertEquals("c1,c3", externalSlotChannelsKey(listOf(plain, privateWithExternal, archivedJoint, activeJoint), serverId = "srv-a"))
    }

    @Test
    fun historyContextPairsOnlyWithHistory30dAndResolvesFromPaywallScope() {
        val channelCtx = RaftUpgradeHistoryContext.Channel(channel = "#roadmap", count = 50, capped = false)
        assertEquals(channelCtx, historyContextForGate(RaftUpgradeGate.History30d, channelCtx))
        assertNull(historyContextForGate(RaftUpgradeGate.General, channelCtx))
        assertNull(historyContextForGate(RaftUpgradeGate.History30d, RaftUpgradeHistoryContext.Channel("#roadmap", 0, false)))
        assertNull(historyContextForGate(RaftUpgradeGate.History30d, RaftUpgradeHistoryContext.Channel(" ", 5, false)))
        assertNull(historyContextForGate(RaftUpgradeGate.History30d, RaftUpgradeHistoryContext.Thread(0, false)))
        assertNull(historyContextForGate(RaftUpgradeGate.History30d, RaftUpgradeHistoryContext.Conversation(0, false)))
        assertNull(historyContextForGate(RaftUpgradeGate.History30d, RaftUpgradeHistoryContext.Target(" ")))
        val targetCtx = RaftUpgradeHistoryContext.Target("2026-09-16T12:00:00.000Z")
        assertEquals(targetCtx, historyContextForGate(RaftUpgradeGate.History30d, targetCtx))

        val hidden50 = HiddenHistory(hiddenCount = 50, hiddenCountCapped = false, parentHidden = false, latest = emptyList())
        val hiddenCapped = HiddenHistory(hiddenCount = 1000, hiddenCountCapped = true, parentHidden = false, latest = emptyList())
        val hiddenZero = HiddenHistory(hiddenCount = 0, hiddenCountCapped = false, parentHidden = true, latest = emptyList())

        assertEquals(
            RaftUpgradeHistoryContext.Channel(channel = "#roadmap", count = 50, capped = false),
            threadHistoryLimitContext(ThreadHistoryPaywallScope.Channel, hidden50, channelName = "roadmap"),
        )
        assertEquals(
            RaftUpgradeHistoryContext.Channel(channel = "#roadmap", count = 1000, capped = true),
            threadHistoryLimitContext(ThreadHistoryPaywallScope.Channel, hiddenCapped, channelName = "#roadmap"),
        )
        // Agent Lounges and unnamed channels fall back to Conversation (web historyPaywallChannelName).
        assertEquals(
            RaftUpgradeHistoryContext.Conversation(count = 50, capped = false),
            threadHistoryLimitContext(ThreadHistoryPaywallScope.Channel, hidden50, channelName = "Lagoon's Lounge", isAgentLounge = true),
        )
        assertEquals(
            RaftUpgradeHistoryContext.Thread(count = 50, capped = false),
            threadHistoryLimitContext(ThreadHistoryPaywallScope.Thread, hidden50, channelName = "roadmap"),
        )
        assertEquals(
            RaftUpgradeHistoryContext.Conversation(count = 50, capped = false),
            threadHistoryLimitContext(ThreadHistoryPaywallScope.Dm, hidden50, channelName = "Alice"),
        )
        assertEquals(
            RaftUpgradeHistoryContext.Conversation(count = 50, capped = false),
            threadHistoryLimitContext(ThreadHistoryPaywallScope.Task, hidden50, channelName = "Task #1"),
        )
        assertNull(threadHistoryLimitContext(ThreadHistoryPaywallScope.Channel, null, channelName = "roadmap"))
        assertNull(threadHistoryLimitContext(ThreadHistoryPaywallScope.Thread, hiddenZero, channelName = "roadmap"))
    }

    @Test
    fun uploadContextPairsOnlyWithUploadMonthlyQuotaAndValidatesQuotaSnapshot() {
        val mib = 1024L * 1024L
        val valid =
            RaftUpgradeUploadContext.MonthlyQuota(
                month = "2026-11",
                limitBytes = 100L * mib,
                remainingBytes = 2L * mib,
                files = listOf(RaftUpgradeUploadFile("demo.mp4", 12L * mib)),
            )
        assertEquals(valid, uploadContextForGate(RaftUpgradeGate.UploadMonthlyQuota, valid))
        assertNull(uploadContextForGate(RaftUpgradeGate.UploadFileSize, valid))
        assertNull(uploadContextForGate(RaftUpgradeGate.General, valid))
        assertNull(uploadContextForGate(RaftUpgradeGate.UploadMonthlyQuota, valid.copy(month = "bad")))
        assertNull(uploadContextForGate(RaftUpgradeGate.UploadMonthlyQuota, valid.copy(limitBytes = 0L)))
        assertNull(uploadContextForGate(RaftUpgradeGate.UploadMonthlyQuota, valid.copy(remainingBytes = -1L)))

        val snapshot =
            SettingsBillingFileUploadQuotaSnapshot(
                month = "2026-11",
                limited = true,
                limitBytes = 100L * mib,
                remainingBytes = 0L,
            )
        assertEquals(
            RaftUpgradeUploadContext.MonthlyQuota(
                month = "2026-11",
                limitBytes = 100L * mib,
                remainingBytes = 0L,
                files = listOf(RaftUpgradeUploadFile("a.png", 10L)),
            ),
            snapshot.toRaftUpgradeMonthlyUploadContext(
                listOf(RaftUpgradeUploadFile("a.png", 10L), RaftUpgradeUploadFile(" ", 5L), RaftUpgradeUploadFile("b.png", -1L))
            ),
        )
        assertNull(snapshot.copy(limited = false).toRaftUpgradeMonthlyUploadContext())
    }

    @Test
    fun nonOwnerProSeatLimitOpensNativeAskSeatsOnlyWhenFlagOnAndOffersUpgrade() {
        val purpose = SeatRequestPurpose.AgentCreate("scout")
        assertTrue(
            raftShouldOpenNativeAskSeatsDialog(
                mode = RaftUpgradeMode.AddSeats,
                isOwner = false,
                proSeatAddEnabled = true,
                offersUpgrade = true,
                purpose = purpose,
            )
        )
        // Owners still go to Plan & Billing WebView (Stripe & Prepaid Add Seats + Alipay).
        assertFalse(
            raftShouldOpenNativeAskSeatsDialog(
                mode = RaftUpgradeMode.AddSeats,
                isOwner = true,
                proSeatAddEnabled = true,
                offersUpgrade = true,
                purpose = purpose,
            )
        )
        // Flag OFF keeps legacy RaftUpgradeDialog behavior unchanged.
        assertFalse(
            raftShouldOpenNativeAskSeatsDialog(
                mode = RaftUpgradeMode.AddSeats,
                isOwner = false,
                proSeatAddEnabled = false,
                offersUpgrade = true,
                purpose = purpose,
            )
        )
        // iOS App Store Guideline 3.1.1: NEVER offer native Ask-an-owner dialog when offersUpgrade is false.
        assertFalse(
            raftShouldOpenNativeAskSeatsDialog(
                mode = RaftUpgradeMode.AddSeats,
                isOwner = false,
                proSeatAddEnabled = true,
                offersUpgrade = false,
                purpose = purpose,
            )
        )
        // Free-plan Upgrade or LimitNotice modes stay on RaftUpgradeDialog; null purpose falls back safely.
        assertFalse(
            raftShouldOpenNativeAskSeatsDialog(
                mode = RaftUpgradeMode.Upgrade,
                isOwner = false,
                proSeatAddEnabled = true,
                offersUpgrade = true,
                purpose = purpose,
            )
        )
        assertFalse(
            raftShouldOpenNativeAskSeatsDialog(
                mode = RaftUpgradeMode.LimitNotice,
                isOwner = false,
                proSeatAddEnabled = true,
                offersUpgrade = true,
                purpose = purpose,
            )
        )
        assertFalse(
            raftShouldOpenNativeAskSeatsDialog(
                mode = RaftUpgradeMode.AddSeats,
                isOwner = false,
                proSeatAddEnabled = true,
                offersUpgrade = true,
                purpose = null,
            )
        )
    }

    @Test
    fun appSumoUploadLimitOutcomeAndContextPreserveSourceAcrossPlatforms() {
        val gib = 1024L * 1024L * 1024L
        assertEquals(
            RaftUpgradeOutcome.Dialog(RaftUpgradeMode.AppSumoUploadLimit),
            raftUpgradeOutcome(RaftUpgradeGate.UploadMonthlyQuota, plan = "pro", linksOut = true, isAppSumoUpload = true),
        )
        assertEquals(
            RaftUpgradeOutcome.Dialog(RaftUpgradeMode.AppSumoUploadLimit),
            raftUpgradeOutcome(RaftUpgradeGate.UploadMonthlyQuota, plan = "pro", linksOut = false, isAppSumoUpload = true),
        )
        assertEquals(
            RaftUpgradeOutcome.None,
            raftUpgradeOutcome(RaftUpgradeGate.UploadMonthlyQuota, plan = "pro", linksOut = true, isAppSumoUpload = false),
        )
        assertFalse(raftUpgradeDoneOnReturn(RaftUpgradeMode.AppSumoUploadLimit, "pro"))
        assertFalse(
            raftShouldOpenNativeAskSeatsDialog(
                mode = RaftUpgradeMode.AppSumoUploadLimit,
                isOwner = false,
                proSeatAddEnabled = true,
                offersUpgrade = true,
                purpose = SeatRequestPurpose.AgentCreate("scout"),
            )
        )

        val appSumoSnapshot =
            SettingsBillingFileUploadQuotaSnapshot(
                month = "2026-11",
                limited = true,
                limitBytes = gib,
                remainingBytes = 0L,
                usedBytes = 4L * gib,
                reservedBytes = 0L,
                source = "appsumo",
            )
        val context = appSumoSnapshot.toRaftUpgradeMonthlyUploadContext()
        assertEquals(
            RaftUpgradeUploadContext.MonthlyQuota(
                month = "2026-11",
                limitBytes = gib,
                remainingBytes = 0L,
                files = emptyList(),
                source = "appsumo",
            ),
            context,
        )
        assertTrue(requireNotNull(context).isAppSumo)
        assertEquals(context, uploadContextForGate(RaftUpgradeGate.UploadMonthlyQuota, context))

        val withoutMonth = appSumoSnapshot.copy(month = null).toRaftUpgradeMonthlyUploadContext()
        assertTrue(requireNotNull(withoutMonth).isAppSumo)
        assertEquals("", withoutMonth.month)
        assertEquals(withoutMonth, uploadContextForGate(RaftUpgradeGate.UploadMonthlyQuota, withoutMonth))
    }

    @Test
    fun planUpgradeCardLaunchResolvesGateSourceServerIdWebUrlAndTelemetry() {
        // Gate mapping matches shared UPGRADE_GATES; unknown/blank/seat-limit gates fall back to General.
        assertEquals(RaftUpgradeGate.History30d, raftUpgradeCardGate("history_30d"))
        assertEquals(RaftUpgradeGate.UploadMonthlyQuota, raftUpgradeCardGate("upload_monthly_quota"))
        assertEquals(RaftUpgradeGate.UploadFileSize, raftUpgradeCardGate("upload_file_size"))
        assertEquals(RaftUpgradeGate.AgentMigration, raftUpgradeCardGate("agent_migration"))
        assertEquals(RaftUpgradeGate.ExternalChannelFreeLimit, raftUpgradeCardGate("external_channel_free_limit"))
        assertEquals(RaftUpgradeGate.ExternalChannelFrozen, raftUpgradeCardGate("external_channel_frozen"))
        assertEquals(RaftUpgradeGate.General, raftUpgradeCardGate("general"))
        assertEquals(RaftUpgradeGate.General, raftUpgradeCardGate(null))
        assertEquals(RaftUpgradeGate.General, raftUpgradeCardGate(" "))
        assertEquals(RaftUpgradeGate.General, raftUpgradeCardGate("future_gate"))
        assertEquals(RaftUpgradeGate.General, raftUpgradeCardGate("seat_limit_invite"))
        assertEquals(RaftUpgradeGate.General, raftUpgradeCardGate("seat_limit_agent_create"))

        // Agent card: source = agent_card, cardMessageId = messageId, serverId = card.sourceServerId ?: currentServerId.
        val agentCard = ThreadActionCard(type = PlanUpgradeActionCardType, sourceServerId = "srv-card")
        assertEquals(
            RaftUpgradeCardLaunch(
                gate = RaftUpgradeGate.History30d,
                targetServerId = "srv-card",
                source = RaftUpgradeSource.AgentCard,
                cardMessageId = "msg-1",
            ),
            resolveUpgradeCardLaunch(RaftUpgradeGate.History30d, "msg-1", agentCard, currentServerId = "srv-current"),
        )
        assertEquals(
            RaftUpgradeCardLaunch(
                gate = RaftUpgradeGate.General,
                targetServerId = "srv-current",
                source = RaftUpgradeSource.AgentCard,
                cardMessageId = "msg-2",
            ),
            resolveUpgradeCardLaunch(
                RaftUpgradeGate.General,
                "msg-2",
                ThreadActionCard(type = PlanUpgradeActionCardType, sourceServerId = null),
                currentServerId = "srv-current",
            ),
        )

        // Member request card: source = member_request, cardMessageId = null (no card funnel telemetry).
        val memberRequestCard =
            ThreadActionCard(
                type = PlanUpgradeActionCardType,
                sourceServerId = "srv-card",
                requesterUserId = "user-member-1",
            )
        assertEquals(
            RaftUpgradeCardLaunch(
                gate = RaftUpgradeGate.UploadMonthlyQuota,
                targetServerId = "srv-card",
                source = RaftUpgradeSource.MemberRequest,
                cardMessageId = null,
            ),
            resolveUpgradeCardLaunch(RaftUpgradeGate.UploadMonthlyQuota, "msg-3", memberRequestCard, currentServerId = "srv-current"),
        )

        // Web handoff URL carries upgradeSource for checkout_started.opened_from attribution.
        assertEquals(
            "https://raft.build/s/acme/settings/billing?upgrade=history_30d&upgradeCanceled=1&upgradeSource=agent_card&lang=en",
            raftUpgradeWebUrl(
                "https://raft.build",
                "acme",
                RaftUpgradeGate.History30d,
                RaftUpgradeMode.Upgrade,
                "en",
                source = RaftUpgradeSource.AgentCard,
            ),
        )
        assertEquals(
            "https://raft.build/s/acme/settings/billing?upgrade=general&upgradeCanceled=1&upgradeSource=member_request&lang=en",
            raftUpgradeWebUrl(
                "https://raft.build",
                "acme",
                RaftUpgradeGate.General,
                RaftUpgradeMode.Upgrade,
                "en",
                source = RaftUpgradeSource.MemberRequest,
            ),
        )

        // Action card event payloads match web emitActionCardEvent.
        assertEquals("""{"eventType":"action_card.open","metadata":{}}""", actionCardEventRequestBody(ActionCardEventOpen))
        assertEquals("""{"eventType":"action_card.dismiss","metadata":{}}""", actionCardEventRequestBody(ActionCardEventDismiss))

        // Dismiss event fires only when closing an agent-card dialog before web handoff.
        val baseRequest =
            RaftUpgradeRequest(
                gate = RaftUpgradeGate.History30d,
                mode = RaftUpgradeMode.Upgrade,
                pagerId = "p-1",
                serverId = "srv-card",
                serverName = "Acme",
                owner = true,
                webUrl = "https://raft.build/s/acme/settings/billing?upgrade=history_30d&upgradeCanceled=1&upgradeSource=agent_card&lang=en",
                source = RaftUpgradeSource.AgentCard,
                cardMessageId = "msg-1",
            )
        assertEquals("msg-1", shouldEmitUpgradeDialogDismissEvent(baseRequest))
        assertNull(shouldEmitUpgradeDialogDismissEvent(baseRequest.copy(waitingForWeb = true)))
        assertNull(shouldEmitUpgradeDialogDismissEvent(baseRequest.copy(source = RaftUpgradeSource.MemberRequest)))
        assertNull(shouldEmitUpgradeDialogDismissEvent(baseRequest.copy(source = null, cardMessageId = null)))
        assertNull(shouldEmitUpgradeDialogDismissEvent(null))
    }
}
