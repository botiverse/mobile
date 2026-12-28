package build.raft.app

import androidx.compose.ui.graphics.Color
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.KeyValueChatLayoutPreferenceStore
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.RAFT_LONG_MESSAGE_COLLAPSE_GLOBAL_REVISION_KEY
import build.raft.app.data.RaftAgentLounge
import build.raft.app.data.RaftLongMessageCollapseConversationPreference
import build.raft.app.data.RaftLongMessageCollapsePreferenceStore
import build.raft.app.data.RaftMessageDisplayPrefs
import build.raft.app.data.RaftMessageDisplayPrefsStore
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.ThreadSnapshot
import build.raft.app.data.raftLongMessageCollapseOverrideKey
import build.raft.app.data.raftLongMessageCollapseParseOverride
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationPermissions
import build.raft.app.model.ConversationSummary
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import build.raft.app.resources.parseRaftPluralForms
import build.raft.app.resources.raftPluralFormFor
import build.raft.app.thread.RaftCodeBlockExpansionCacheLimit
import build.raft.app.thread.RaftLongMessageBodyLayoutState
import build.raft.app.thread.RaftLongMessageCollapseController
import build.raft.app.thread.RaftLongMessageCollapseConversationSetting
import build.raft.app.thread.RaftLongMessageRawScrollRequest
import build.raft.app.thread.RaftStickyCollapseCandidate
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadQuoteReplyBlock
import build.raft.app.thread.longMessageCollapseConversationId
import build.raft.app.thread.parseThreadQuoteRenderSegments
import build.raft.app.thread.raftCodeBlockCollapseKey
import build.raft.app.thread.raftCodeBlockCollapseScrollPlan
import build.raft.app.thread.raftCodeBlockSourceLineCount
import build.raft.app.thread.raftCollapseThresholdPx
import build.raft.app.thread.raftForwardPreviewTruncatedText
import build.raft.app.thread.raftLongMessageCollapsible
import build.raft.app.thread.raftLongMessageFadeHeightPx
import build.raft.app.thread.raftLongMessageMayExceedCollapseThreshold
import build.raft.app.thread.raftLongMessageSearchHitInBody
import build.raft.app.thread.raftLongMessageToggleScrollPlan
import build.raft.app.thread.selectStickyCollapseTarget
import build.raft.app.thread.toRaftThreadPayload
import build.raft.app.thread.withContentSliceFrom
import build.raft.app.thread.threadQuoteReplyBlocksFromRenderSegments
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

// The viewport-fraction tests run without the fixed 320dp cap.
private const val NoCap = Int.MAX_VALUE

class RaftLongMessageCollapseTest {
    // --- threshold -------------------------------------------------------------------------

    @Test
    fun bodyCollapsesOnlyWhenTallerThanThresholdPlusMinimumHiddenPart() {
        assertFalse(raftLongMessageCollapsible(false, contentHeightPx = 1600, thresholdPx = 1600, minHiddenPx = 100))
        assertFalse(raftLongMessageCollapsible(false, contentHeightPx = 1700, thresholdPx = 1600, minHiddenPx = 100))
        assertTrue(raftLongMessageCollapsible(false, contentHeightPx = 1701, thresholdPx = 1600, minHiddenPx = 100))
    }

    @Test
    fun nothingCollapsesBeforeTheViewportIsKnown() {
        assertFalse(raftLongMessageCollapsible(false, contentHeightPx = 99_999, thresholdPx = 0, minHiddenPx = 0))
    }

    // --- one-way re-evaluation -------------------------------------------------------------

    @Test
    fun lateLoadingImageTurnsBodyCollapsibleAndSmallShrinksDoNotFlapIt() {
        val controller = RaftLongMessageCollapseController()
        controller.onViewportMeasured(1080, 2000, maxThresholdPx = NoCap) // threshold 1600
        assertFalse(controller.recordMeasurement("m1", "m1:a", contentHeightPx = 900, minHiddenPx = 48))
        assertFalse(controller.isCollapsible("m1:a"))
        // Image finishes loading: taller than the threshold.
        assertTrue(controller.recordMeasurement("m1", "m1:a", contentHeightPx = 2400, minHiddenPx = 48))
        assertTrue(controller.isCollapsible("m1:a"))
        // A small shrink inside the hysteresis band (placeholder swap) keeps it collapsible...
        assertTrue(controller.recordMeasurement("m1", "m1:a", contentHeightPx = 1620, minHiddenPx = 48))
        // ...while a fresh body of that height would not have collapsed.
        assertFalse(controller.recordMeasurement("m2", "m2:a", contentHeightPx = 1620, minHiddenPx = 48))
    }

    @Test
    fun editedContentIsMeasuredAfresh() {
        val controller = RaftLongMessageCollapseController()
        controller.onViewportMeasured(1080, 2000, maxThresholdPx = NoCap)
        assertTrue(controller.recordMeasurement("m1", "m1:long", contentHeightPx = 3000, minHiddenPx = 48))
        assertFalse(controller.recordMeasurement("m1", "m1:short", contentHeightPx = 300, minHiddenPx = 48))
    }

    @Test
    fun expandedStateIsPerMessageIdAndSurvivesRemeasurement() {
        val controller = RaftLongMessageCollapseController()
        controller.onViewportMeasured(1080, 2000, maxThresholdPx = NoCap)
        controller.recordMeasurement("m1", "m1:a", 3000, 48)
        controller.setExpanded("m1", true)
        // Row scrolled away and back: measured again, still expanded.
        controller.recordMeasurement("m1", "m1:a", 3000, 48)
        assertTrue(controller.isExpanded("m1"))
        assertFalse(controller.isExpanded("m2"))
        controller.setExpanded("m1", false)
        assertFalse(controller.isExpanded("m1"))
    }

    // --- auto-expand -----------------------------------------------------------------------

    @Test
    fun jumpToMessageAutoExpands() {
        val controller = RaftLongMessageCollapseController()
        controller.autoExpand("m1")
        assertTrue(controller.isExpanded("m1"))
        controller.autoExpand(null)
        controller.autoExpand(" ")
        assertFalse(controller.isExpanded(" "))
    }

    @Test
    fun searchHitExpandsOnlyWhenTheBodyContainsTheQuery() {
        assertTrue(raftLongMessageSearchHitInBody("line 1\n...\nthe Needle is here", "needle"))
        assertFalse(raftLongMessageSearchHitInBody("nothing relevant", "needle"))
        assertFalse(raftLongMessageSearchHitInBody("anything", "   "))
    }

    // --- scroll anchoring ------------------------------------------------------------------

    @Test
    fun bottomUpExpandMovesTheRowBottomDownSoTheTopStays() {
        // Reversed list of 10: forward 5 is raw 4. Its bottom sits 500px above the bottom edge.
        val plan =
            raftLongMessageToggleScrollPlan(
                reverseLayout = true,
                expanding = true,
                forwardIndex = 5,
                totalItemsCount = 10,
                itemTopBefore = 200,
                rawItemOffsetBefore = 500,
                heightDelta = 1400
            )
        assertEquals(200, plan.desiredTop)
        // New raw offset = 500 - 1400 = -900 -> requested as first visible scrolled 900px past the edge.
        assertEquals(RaftLongMessageRawScrollRequest(rawIndex = 4, scrollOffset = 900), plan.rawScrollRequest)
    }

    // --- effective setting (decoupled Appearance + per-channel) ----------------------------

    @Test
    fun appearanceSettingAndPerChannelFoldSoonerAreIndependentAndDefaultOff() = runBlocking {
        val kv = InMemoryRaftKeyValueStore()
        val store = RaftLongMessageCollapsePreferenceStore(kv)
        val chatLayout = KeyValueChatLayoutPreferenceStore(kv)

        // Both default OFF.
        assertFalse(store.readGlobalEnabled())
        assertFalse(store.readLocalChannelEnabled("srv-1", "ch-1"))
        assertFalse(store.readConversation("srv-1", "ch-1").effective)

        // Turning Appearance "Fold long messages" ON does NOT turn on per-channel 320dp mode.
        chatLayout.saveLongMessageCollapseEnabled(true)
        assertTrue(store.readGlobalEnabled())
        assertFalse(store.readLocalChannelEnabled("srv-1", "ch-1"))
        assertFalse(store.readConversation("srv-1", "ch-1").effective)
        assertFalse(
            RaftLongMessageCollapseConversationSetting(
                preference = store.readConversation("srv-1", "ch-1"),
                available = true,
                onSetEnabled = {},
            ).effective,
        )

        // Turning per-channel "Fold messages sooner" ON is scoped to that server + channel.
        chatLayout.saveLongMessageCollapseEnabled(false)
        val enabled = store.setConversationEnabled("srv-1", "ch-1", enabled = true)
        assertTrue(enabled.localChannelEnabled)
        assertTrue(enabled.effective)
        assertEquals("on", kv.getString(raftLongMessageCollapseOverrideKey("srv-1", "ch-1")))
        assertFalse(store.readConversation("srv-1", "ch-2").effective)
        assertFalse(store.readConversation("srv-2", "ch-1").effective)

        // Toggling Appearance ON and back OFF does NOT void or alter per-channel settings.
        chatLayout.saveLongMessageCollapseEnabled(true)
        assertTrue(store.readLocalChannelEnabled("srv-1", "ch-1"))
        assertTrue(store.readConversation("srv-1", "ch-1").effective)
        assertFalse(store.readConversation("srv-1", "ch-2").effective)

        chatLayout.saveLongMessageCollapseEnabled(false)
        assertTrue(store.readLocalChannelEnabled("srv-1", "ch-1"))
        assertTrue(store.readConversation("srv-1", "ch-1").effective)

        // Turning per-channel OFF clears its key regardless of Appearance state.
        chatLayout.saveLongMessageCollapseEnabled(true)
        val disabled = store.setConversationEnabled("srv-1", "ch-1", enabled = false)
        assertFalse(disabled.localChannelEnabled)
        assertFalse(disabled.effective)
        assertNull(kv.getString(raftLongMessageCollapseOverrideKey("srv-1", "ch-1")))

        // Account value wins over device-local per-channel state when present.
        assertTrue(
            RaftLongMessageCollapseConversationSetting(
                preference = RaftLongMessageCollapseConversationPreference(globalEnabled = false, channelOverride = null),
                available = true,
                onSetEnabled = {},
                accountEnabled = true,
            ).effective,
        )
        assertFalse(
            RaftLongMessageCollapseConversationSetting(
                preference = RaftLongMessageCollapseConversationPreference(globalEnabled = true, channelOverride = true),
                available = true,
                onSetEnabled = {},
                accountEnabled = false,
            ).effective,
        )
    }

    @Test
    fun globalDefaultsOffButAnExplicitChoiceIsKept() {
        val fresh = RaftLongMessageCollapsePreferenceStore(InMemoryRaftKeyValueStore())
        assertFalse(fresh.readGlobalEnabled())
        val optedIn = RaftLongMessageCollapsePreferenceStore(globalOnStore())
        assertTrue(optedIn.readGlobalEnabled())
        val optedOut =
            RaftLongMessageCollapsePreferenceStore(
                InMemoryRaftKeyValueStore(mapOf(GlobalCollapseKey to "false"))
            )
        assertFalse(optedOut.readGlobalEnabled())
    }

    @Test
    fun migrateToAccountOnceDoesNotMigrateAppearanceOnIntoPerChannelCompactMode() = runBlocking {
        val kv = globalOnStore()
        val store = RaftLongMessageCollapsePreferenceStore(kv)
        val previousApiProvider = RaftMessageDisplayPrefsStore.apiProvider
        var patchAttempts = 0
        RaftMessageDisplayPrefsStore.apiProvider = {
            patchAttempts += 1
            null
        }
        try {
            // Appearance is ON, but channel has NO explicit per-channel opt-in -> must not write to account.
            store.migrateToAccountOnce(
                serverId = "srv-1",
                channelId = "ch-1",
                account = RaftMessageDisplayPrefs(collapseLongMessages = false, prefsVersion = 0L),
            )
            assertEquals(0, patchAttempts)
        } finally {
            RaftMessageDisplayPrefsStore.apiProvider = previousApiProvider
        }
    }

    @Test
    fun legacyOverrideEntriesRespectHistoricalVoidStateAndPruneCleanly() = runBlocking {
        // Legacy "off@0" is treated as OFF and pruned on housekeeping.
        val offKv =
            InMemoryRaftKeyValueStore(
                mapOf(GlobalCollapseKey to "true", raftLongMessageCollapseOverrideKey("srv", "ch") to "off@0")
            )
        val offStore = RaftLongMessageCollapsePreferenceStore(offKv)
        assertFalse(offStore.readLocalChannelEnabled("srv", "ch"))
        offStore.pruneVoidOverride("srv", "ch")
        assertNull(offKv.getString(raftLongMessageCollapseOverrideKey("srv", "ch")))

        // Legacy live "on@0" at revision 0 stays live even when Appearance toggles.
        val liveOnKv =
            InMemoryRaftKeyValueStore(
                mapOf(raftLongMessageCollapseOverrideKey("srv", "ch") to "on@0")
            )
        val liveOnStore = RaftLongMessageCollapsePreferenceStore(liveOnKv)
        assertTrue(liveOnStore.readLocalChannelEnabled("srv", "ch"))
        KeyValueChatLayoutPreferenceStore(liveOnKv).saveLongMessageCollapseEnabled(true)
        assertTrue(liveOnStore.readLocalChannelEnabled("srv", "ch"))

        // Legacy already-voided "on@0" at revision 1 does not resurrect.
        val voidedOnKv =
            InMemoryRaftKeyValueStore(
                mapOf(
                    RAFT_LONG_MESSAGE_COLLAPSE_GLOBAL_REVISION_KEY to "1",
                    raftLongMessageCollapseOverrideKey("srv", "ch") to "on@0",
                )
            )
        val voidedOnStore = RaftLongMessageCollapsePreferenceStore(voidedOnKv)
        assertFalse(voidedOnStore.readLocalChannelEnabled("srv", "ch"))
        assertNull(raftLongMessageCollapseParseOverride("maybe"))
        assertNull(raftLongMessageCollapseParseOverride("on@x"))
    }

    @Test
    fun replyThreadUsesItsParentConversationOverride() {
        assertEquals(
            "parent",
            RaftThreadScreenPayload(
                status = "content",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                sourceThreadId = "thread",
                parentChannelId = "parent"
            ).longMessageCollapseConversationId()
        )
        assertNull(
            RaftThreadScreenPayload(
                status = "content",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                sourceThreadId = "thread",
                parentChannelId = null
            ).longMessageCollapseConversationId()
        )
        assertEquals(
            "chan",
            RaftThreadScreenPayload(status = "content", surfaceKind = RaftThreadSurfaceKind.Channel, sourceThreadId = "chan")
                .longMessageCollapseConversationId()
        )
        assertNull(
            RaftThreadScreenPayload(
                status = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "unjoined-chan",
                joined = false
            ).longMessageCollapseConversationId()
        )
        assertEquals(
            "dm",
            RaftThreadScreenPayload(status = "content", surfaceKind = RaftThreadSurfaceKind.DirectMessage, sourceThreadId = "dm", joined = false)
                .longMessageCollapseConversationId()
        )
        // Loading routes fail closed when Home has not confirmed membership (except DMs).
        assertNull(
            RaftThreadScreenPayload(
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "unknown-chan",
                joined = true,
            ).longMessageCollapseConversationId()
        )
        assertNull(
            RaftThreadScreenPayload(
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                sourceThreadId = "thread",
                parentChannelId = "unknown-parent",
                joined = true,
            ).longMessageCollapseConversationId()
        )
        assertEquals(
            "dm",
            RaftThreadScreenPayload(
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                sourceThreadId = "dm",
                joined = false,
            ).longMessageCollapseConversationId()
        )
        // Denied / errored routes must never request display settings even when joined stayed at default true.
        assertNull(
            RaftThreadScreenPayload(
                status = "no_permission",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "denied-chan",
                joined = true,
            ).longMessageCollapseConversationId()
        )
        assertNull(
            RaftThreadScreenPayload(
                status = "error",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "errored-chan",
                joined = true,
            ).longMessageCollapseConversationId()
        )
    }

    @Test
    fun taskConversationNeverRequestsItsOwnIdAndUsesJoinedOrDmParent() {
        val loadingTaskRoute =
            RaftThreadScreenPayload(
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = RaftTaskConversationChannelKind,
                sourceThreadId = "task-conv-1",
                streamChannelId = "task-conv-1",
            )
        val settledJoinedTaskRoute = loadingTaskRoute.copy(status = "content", joined = true)
        val settledUnjoinedTaskRoute = loadingTaskRoute.copy(status = "content", joined = false)
        // Before the task conversation's parent channel resolves, no display-settings request may fire.
        assertNull(loadingTaskRoute.longMessageCollapseConversationId())
        assertNull(settledJoinedTaskRoute.longMessageCollapseConversationId())
        assertNull(loadingTaskRoute.longMessageCollapseConversationId(homeContent = null, taskParentChannelId = null))

        // While loading, fail closed when Home has not confirmed parent membership.
        assertNull(loadingTaskRoute.longMessageCollapseConversationId(resolvedParentChannelId = "unknown-parent"))
        assertEquals(
            "parent-chan",
            loadingTaskRoute.longMessageCollapseConversationId(resolvedParentChannelId = "parent-chan", parentJoined = true)
        )
        assertNull(
            loadingTaskRoute.longMessageCollapseConversationId(resolvedParentChannelId = "unjoined-parent", parentJoined = false)
        )

        // Once settled, follow payload.joined (so live Join overrides stale Home joined=false) and always allow DM parents.
        assertEquals("parent-chan", settledJoinedTaskRoute.longMessageCollapseConversationId(resolvedParentChannelId = "parent-chan"))
        assertNull(settledUnjoinedTaskRoute.longMessageCollapseConversationId(resolvedParentChannelId = "unjoined-parent"))
        assertEquals(
            "unjoined-parent",
            settledJoinedTaskRoute.longMessageCollapseConversationId(resolvedParentChannelId = "unjoined-parent", parentJoined = false)
        )
        assertEquals(
            "dm-parent",
            settledUnjoinedTaskRoute.longMessageCollapseConversationId(
                resolvedParentChannelId = "dm-parent",
                parentJoined = false,
                parentIsDirectMessage = true
            )
        )

        val homeContent =
            SharedHomeContentState.Content(
                snapshot =
                    HomeSnapshot(
                        server = ServerSummary(id = ServerId("srv-1"), name = "Raft"),
                        currentMember =
                            MemberProfile(
                                id = MemberId("u1"),
                                displayName = "Artin",
                                handle = "artin",
                                kind = MemberKind.Human,
                                presence = Presence.Active,
                            ),
                        channels =
                            listOf(
                                HomeChannelRow(
                                    threadId = ThreadId("joined-ch"),
                                    channelId = ChannelId("joined-ch"),
                                    name = "joined",
                                    kind = ConversationKind.Channel,
                                    joined = true,
                                    permissions = ConversationPermissions(canRead = true, canSend = true),
                                ),
                                HomeChannelRow(
                                    threadId = ThreadId("unjoined-ch"),
                                    channelId = ChannelId("unjoined-ch"),
                                    name = "unjoined",
                                    kind = ConversationKind.Channel,
                                    joined = false,
                                    permissions = ConversationPermissions(canRead = true, canSend = false),
                                ),
                            ),
                        directMessages =
                            listOf(
                                HomeDirectMessageRow(
                                    threadId = ThreadId("dm-1"),
                                    channelId = ChannelId("dm-1"),
                                    name = "Lagoon",
                                    kind = ConversationKind.DirectMessage,
                                    joined = false,
                                    permissions = ConversationPermissions(canRead = true, canSend = true),
                                ),
                            ),
                        unreadTotal = 0,
                    ),
                session =
                    StoredAuthSession(
                        user = StoredAuthUser(id = "u1", email = "artin@slock.ai", displayName = "Artin"),
                        accessToken = "access",
                        refreshToken = "refresh",
                        selectedServerId = "srv-1",
                    ),
            )

        assertEquals(
            "joined-ch",
            loadingTaskRoute.longMessageCollapseConversationId(homeContent = homeContent, taskParentChannelId = ChannelId("joined-ch"))
        )
        assertNull(
            loadingTaskRoute.longMessageCollapseConversationId(homeContent = homeContent, taskParentChannelId = ChannelId("unjoined-ch"))
        )
        assertNull(
            loadingTaskRoute.longMessageCollapseConversationId(homeContent = homeContent, taskParentChannelId = ChannelId("missing-from-home"))
        )
        assertEquals(
            "dm-1",
            loadingTaskRoute.longMessageCollapseConversationId(homeContent = homeContent, taskParentChannelId = ChannelId("dm-1"))
        )
        // Live Join inside a task conversation overrides stale Home joined=false.
        assertEquals(
            "unjoined-ch",
            settledJoinedTaskRoute.longMessageCollapseConversationId(homeContent = homeContent, taskParentChannelId = ChannelId("unjoined-ch"))
        )
        // Top-level loading channel uses Home's joined flag and fails closed if absent from Home.
        assertEquals(
            "joined-ch",
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "joined-ch",
                status = "loading",
                joined = true,
            ).longMessageCollapseConversationId(homeContent = homeContent)
        )
        assertNull(
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "unjoined-ch",
                status = "loading",
                joined = true,
            ).longMessageCollapseConversationId(homeContent = homeContent)
        )
        assertNull(
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "missing-lounge",
                status = "loading",
                joined = true,
            ).longMessageCollapseConversationId(homeContent = homeContent)
        )
        // After a live Join updates payload to content+joined=true, stale Home joined=false does not block it.
        assertEquals(
            "unjoined-ch",
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "unjoined-ch",
                status = "content",
                joined = true,
            ).longMessageCollapseConversationId(homeContent = homeContent)
        )
        // Durable stand-in frames and frames whose canonical membership is still unknown fail closed on Home membership.
        assertNull(
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "unjoined-ch",
                status = "content",
                durableLastKnown = true,
                joined = true,
            ).longMessageCollapseConversationId(homeContent = homeContent)
        )
        assertEquals(
            "joined-ch",
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "joined-ch",
                status = "content",
                durableLastKnown = true,
                joined = true,
            ).longMessageCollapseConversationId(homeContent = homeContent)
        )
        assertNull(
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "unjoined-ch",
                status = "content",
                canonicalAccessKnown = false,
                joined = true,
            ).longMessageCollapseConversationId(homeContent = homeContent)
        )
    }

    @Test
    fun unjoinedAgentLoungeSkipsDisplaySettingsEvenWithSyntheticJoinedTrue() {
        val knownLounges =
            mapOf(
                "lounge-unjoined" to
                    RaftAgentLounge(
                        channelId = ChannelId("lounge-unjoined"),
                        agentId = "agent-1",
                        joined = false,
                        canPost = true,
                    ),
                "lounge-joined" to
                    RaftAgentLounge(
                        channelId = ChannelId("lounge-joined"),
                        agentId = "agent-2",
                        joined = true,
                        canPost = true,
                    ),
            )
        // Settled Lounge payloads stamp synthetic joined = true so the composer opens without a Join step,
        // yet the server rejects /message-display-settings with 404 channel_not_found when joined == false.
        assertNull(
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "lounge-unjoined",
                status = "content",
                joined = true,
            ).longMessageCollapseConversationId(homeContent = null, knownLounges = knownLounges)
        )
        assertEquals(
            "lounge-joined",
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "lounge-joined",
                status = "content",
                joined = true,
            ).longMessageCollapseConversationId(homeContent = null, knownLounges = knownLounges)
        )
        // Reply threads and task conversations inside an unjoined Lounge also skip display settings.
        assertNull(
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                sourceThreadId = "reply-1",
                parentChannelId = "lounge-unjoined",
                status = "content",
                joined = true,
            ).longMessageCollapseConversationId(homeContent = null, knownLounges = knownLounges)
        )
        assertNull(
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = RaftTaskConversationChannelKind,
                sourceThreadId = "task-conv-1",
                status = "content",
                joined = true,
            ).longMessageCollapseConversationId(
                homeContent = null,
                taskParentChannelId = ChannelId("lounge-unjoined"),
                knownLounges = knownLounges,
            )
        )
        assertEquals(
            "lounge-joined",
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                sourceThreadId = "reply-2",
                parentChannelId = "lounge-joined",
                status = "content",
                joined = true,
            ).longMessageCollapseConversationId(homeContent = null, knownLounges = knownLounges)
        )
    }

    @Test
    fun syntheticThreadOrTaskLoadedOntoBareChannelSurfaceFailsClosedForDisplaySettings() {
        val bareChannelBase =
            RaftThreadScreenPayload(
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "thread-sub-1",
                streamChannelId = "thread-sub-1",
                joined = true,
                canonicalAccessKnown = true,
            )
        val syntheticThreadSnapshot =
            ThreadSnapshot(
                conversation =
                    ConversationSummary(
                        threadId = ThreadId("thread-sub-1"),
                        channelId = ChannelId("thread-sub-1"),
                        channelType = RaftThreadSurfaceKind.ReplyThread,
                        kind = ConversationKind.Thread,
                        name = "thread-sub-1",
                        joined = false,
                        membershipKnown = false,
                    ),
                messages = emptyList(),
            )
        val mappedPatch = syntheticThreadSnapshot.toRaftThreadPayload(bareChannelBase, currentUserId = "u1")
        assertEquals(RaftThreadSurfaceKind.ReplyThread, mappedPatch.channelKind)
        assertFalse(mappedPatch.canonicalAccessKnown)

        // Merging the loaded synthetic-thread patch onto the bare-channel base must adopt both
        // `channelKind = "thread"` and `canonicalAccessKnown = false` so message-display-settings
        // fails closed and nested reply actions stay disabled.
        val mergedThread = bareChannelBase.withContentSliceFrom(mappedPatch)
        assertEquals(RaftThreadSurfaceKind.ReplyThread, mergedThread.channelKind)
        assertFalse(mergedThread.canonicalAccessKnown)
        assertFalse(mergedThread.showReplyActions)
        assertNull(mergedThread.longMessageCollapseConversationId())

        // Even if `canonicalAccessKnown` were true, `channelKind == "thread"` still fails closed
        // without a parent channel and never sends the thread's own id.
        assertNull(
            mergedThread.copy(canonicalAccessKnown = true, joined = true).longMessageCollapseConversationId()
        )
        assertEquals(
            "parent-chan-1",
            mergedThread.copy(
                canonicalAccessKnown = true,
                joined = true,
                parentChannelId = "parent-chan-1",
            ).longMessageCollapseConversationId()
        )

        // Same adoption guard when a task conversation loads onto a bare Channel base.
        val bareTaskBase = bareChannelBase.copy(sourceThreadId = "task-sub-1", streamChannelId = "task-sub-1")
        val taskPatch =
            bareTaskBase.copy(
                status = "content",
                channelKind = RaftTaskConversationChannelKind,
                canonicalAccessKnown = false,
            )
        val mergedTask = bareTaskBase.withContentSliceFrom(taskPatch)
        assertEquals(RaftTaskConversationChannelKind, mergedTask.channelKind)
        assertFalse(mergedTask.canonicalAccessKnown)
        assertNull(mergedTask.longMessageCollapseConversationId())

        // An already-typed, settled task conversation must NOT downgrade canonicalAccessKnown on
        // a background content refresh whose parent detail fetch transiently failed.
        val settledTask =
            bareTaskBase.copy(
                status = "content",
                channelKind = RaftTaskConversationChannelKind,
                canonicalAccessKnown = true,
            )
        val transientTaskRefresh = settledTask.withContentSliceFrom(taskPatch)
        assertEquals(RaftTaskConversationChannelKind, transientTaskRefresh.channelKind)
        assertTrue(transientTaskRefresh.canonicalAccessKnown)

        // A durable stand-in jump island (`durableLastKnown = true`, default `canonicalAccessKnown = true`)
        // must neither forge `canonicalAccessKnown = true` nor adopt sub-conversation channelKind.
        val durableIslandPatch =
            bareChannelBase.copy(
                status = "content",
                channelKind = RaftThreadSurfaceKind.ReplyThread,
                durableLastKnown = true,
                canonicalAccessKnown = true,
            )
        val withDurableOnUnsettled =
            bareChannelBase.copy(canonicalAccessKnown = false).withContentSliceFrom(durableIslandPatch)
        assertEquals(RaftThreadSurfaceKind.Channel, withDurableOnUnsettled.channelKind)
        assertFalse(withDurableOnUnsettled.canonicalAccessKnown)
    }

    // --- forward bundle preview (kept from the old text preview) ---------------------------

    @Test
    fun forwardPreviewTruncationNeverSplitsSurrogatePairs() {
        val body = "a".repeat(9) + "😀" + "b".repeat(10)
        val preview = raftForwardPreviewTruncatedText(body, lineLimit = 8, charLimit = 10)
        assertEquals("a".repeat(9) + "…", preview)
        assertNull(raftForwardPreviewTruncatedText("short", lineLimit = 8, charLimit = 10))
    }

    @Test
    fun expandedPeekAvoidsStateAllocationAndFadeResourcesAreReused() {
        val controller = RaftLongMessageCollapseController()
        assertFalse(controller.isExpandedPeek("short-msg"))
        assertEquals(0, controller.expandedStateCountForTest(), "peeking untouched rows must not allocate MutableState")

        controller.autoExpand("focused-msg")
        assertTrue(controller.isExpandedPeek("focused-msg"))
        assertEquals(1, controller.expandedStateCountForTest())
        assertFalse(controller.hasFadePaintAllocatedForTest(), "fade Paint must stay unallocated until a row actually clips")

        val layoutState = RaftLongMessageBodyLayoutState()
        val brush1 = layoutState.fadeBrushFor(height = 960f, fade = 144f)
        val brush2 = layoutState.fadeBrushFor(height = 960f, fade = 144f)
        val brush3 = layoutState.fadeBrushFor(height = 800f, fade = 144f)
        assertSame(brush1, brush2, "same geometry must reuse cached fade Brush")
        assertNotSame(brush1, brush3, "height change must rebuild fade Brush")

        // Opaque surface scrim brushes cache by (height, fade, fadeBackgroundColor).
        val scrim1 = layoutState.fadeBrushFor(height = 960f, fade = 144f, fadeBackgroundColor = Color.White)
        val scrim2 = layoutState.fadeBrushFor(height = 960f, fade = 144f, fadeBackgroundColor = Color.White)
        val scrimDark = layoutState.fadeBrushFor(height = 960f, fade = 144f, fadeBackgroundColor = Color.Black)
        val fallbackTranslucent = layoutState.fadeBrushFor(height = 960f, fade = 144f, fadeBackgroundColor = Color.White.copy(alpha = 0.5f))
        val fallbackNull = layoutState.fadeBrushFor(height = 960f, fade = 144f, fadeBackgroundColor = null)
        assertSame(scrim1, scrim2, "same opaque color and geometry must reuse cached scrim Brush")
        assertNotSame(scrim1, scrimDark, "surface color change must rebuild scrim Brush")
        assertNotSame(scrimDark, fallbackTranslucent, "translucent color must switch to fallback alpha mask")
        assertSame(fallbackTranslucent, fallbackNull, "translucent color and null share fallback mask key")
    }

    @Test
    fun shortPlainMessagesTakeCollapsiblePassThroughWhileRichOrTallCandidatesMeasure() {
        assertFalse(
            raftLongMessageMayExceedCollapseThreshold(
                body = "Looks good, ship it!",
                hasBilingualOriginalBody = false,
            )
        )
        assertFalse(
            raftLongMessageMayExceedCollapseThreshold(
                body = "line 1\nline 2\nline 3\nline 4",
                hasBilingualOriginalBody = false,
            )
        )
        assertTrue(
            raftLongMessageMayExceedCollapseThreshold(
                body = "line 1\nline 2\nline 3\nline 4\nline 5",
                hasBilingualOriginalBody = false,
            )
        )
        assertTrue(
            raftLongMessageMayExceedCollapseThreshold(
                body = "a".repeat(180),
                hasBilingualOriginalBody = false,
            )
        )
        assertTrue(
            raftLongMessageMayExceedCollapseThreshold(
                body = "short",
                hasBilingualOriginalBody = true,
            )
        )
        assertTrue(
            raftLongMessageMayExceedCollapseThreshold(
                body = "short",
                hasBilingualOriginalBody = false,
                hasResolvedQuotes = true,
            )
        )
        assertTrue(
            raftLongMessageMayExceedCollapseThreshold(
                body = "![img](https://example.test/a.png)",
                hasBilingualOriginalBody = false,
            )
        )
        assertTrue(
            raftLongMessageMayExceedCollapseThreshold(
                body = "short",
                hasBilingualOriginalBody = false,
                fontScale = 1.5f,
            )
        )
        // Auto-fold ON admits short fenced code blocks so chat code-block folding always attaches,
        // while keeping plain short messages on the zero-overhead pass-through.
        assertFalse(
            raftLongMessageMayExceedCollapseThreshold(
                body = "```kotlin\nval a = 1\n```",
                hasBilingualOriginalBody = false,
                autoFoldEnabled = false,
            )
        )
        assertTrue(
            raftLongMessageMayExceedCollapseThreshold(
                body = "```kotlin\nval a = 1\n```",
                hasBilingualOriginalBody = false,
                autoFoldEnabled = true,
            )
        )
        assertTrue(
            raftLongMessageMayExceedCollapseThreshold(
                body = "~~~\nval a = 1\n~~~",
                hasBilingualOriginalBody = false,
                autoFoldEnabled = true,
            )
        )
        assertFalse(
            raftLongMessageMayExceedCollapseThreshold(
                body = "Looks good!",
                hasBilingualOriginalBody = false,
                autoFoldEnabled = true,
            )
        )
    }

    // --- Appearance "Fold long messages" (slock#19321/#19328/#19336, #proj-chat:#76) -------

    @Test
    fun longMessageAutoFoldServerFlagIsRetiredAndUnregistered() {
        assertFalse("long_message_auto_fold_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertEquals(REGISTERED_SERVER_FEATURE_FLAG_KEYS.distinct(), REGISTERED_SERVER_FEATURE_FLAG_KEYS)

        val now = { 1_000L }
        val registry = DiagnosticFeatureFlagOverrideRegistry(now, ReadStateV1DiagnosticOverrideController(now))
        assertFalse("long_message_auto_fold_v0" in registry.supportedKeys)
    }

    @Test
    fun autoFoldThresholdsMatchWebMessageAndCodeBlockFormulas() {
        // Default 600dp / 80%, compact 320dp / 80%, code block 360dp / 60%, 160dp floor, 28dp toggle reserve.
        assertEquals(0, raftCollapseThresholdPx(0, 600, 0.8f, 160, 28, 48))
        assertEquals(600, raftCollapseThresholdPx(800, 600, 0.8f, 160, 28, 48))
        assertEquals(400, raftCollapseThresholdPx(500, 600, 0.8f, 160, 28, 48))
        assertEquals(152, raftCollapseThresholdPx(180, 600, 0.8f, 160, 28, 48))
        assertEquals(80, raftCollapseThresholdPx(100, 600, 0.8f, 160, 28, 48))
        assertEquals(48, raftCollapseThresholdPx(60, 600, 0.8f, 160, 28, 48))

        assertEquals(320, raftCollapseThresholdPx(800, 320, 0.8f, 160, 28, 48))
        assertEquals(360, raftCollapseThresholdPx(800, 360, 0.6f, 160, 28, 48))
        assertEquals(240, raftCollapseThresholdPx(400, 360, 0.6f, 160, 28, 48))
        assertEquals(160, raftCollapseThresholdPx(220, 360, 0.6f, 160, 28, 48))

        // Short fade below 120dp, full fade at >= 120dp.
        assertEquals(24f, raftLongMessageFadeHeightPx(119, shortFadeMinHeightPx = 120, shortFadePx = 24f, longFadePx = 48f))
        assertEquals(48f, raftLongMessageFadeHeightPx(120, shortFadeMinHeightPx = 120, shortFadePx = 24f, longFadePx = 48f))
        assertEquals(48f, raftLongMessageFadeHeightPx(0, shortFadeMinHeightPx = 120, shortFadePx = 24f, longFadePx = 48f))
    }

    @Test
    fun controllerSwitchesBetweenFlagOffDefault600AndCompact320AndClearsLatchOnGrowth() {
        val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = false, initialCompactMode = true)
        controller.onViewportMeasured(
            width = 390,
            height = 800,
            defaultMaxPx = 600,
            compactMaxPx = 320,
            codeBlockMaxPx = 360,
            minFloorPx = 160,
            minSafeFloorPx = 48,
            toggleReservePx = 28,
        )
        assertEquals(320, controller.thresholdPx)
        assertEquals(0, controller.codeBlockThresholdPx)

        // Enable auto-fold with compact OFF -> 600dp outer + 360dp code block.
        assertTrue(controller.recordMeasurement("m1", "m1:body", contentHeightPx = 620, minHiddenPx = 48))
        assertTrue(controller.isCollapsible("m1:body"))

        controller.updateMode(autoFoldEnabled = true, compactMode = false)
        assertEquals(600, controller.thresholdPx)
        assertEquals(360, controller.codeBlockThresholdPx)
        // Latch cleared on threshold growth: 620 is within 600 + 48 hysteresis band -> no longer collapses.
        assertFalse(controller.isCollapsible("m1:body"))
        assertFalse(controller.recordMeasurement("m1", "m1:body", contentHeightPx = 620, minHiddenPx = 48))

        // Compact opt-in ON while auto-fold ON -> 320dp outer + 360dp code block.
        controller.updateMode(autoFoldEnabled = true, compactMode = true)
        assertEquals(320, controller.thresholdPx)
        assertEquals(360, controller.codeBlockThresholdPx)
        assertTrue(controller.recordMeasurement("m1", "m1:body", contentHeightPx = 620, minHiddenPx = 48))
    }

    @Test
    fun codeBlockSourceLineCountIgnoresSingleTrailingNewlineSentinel() {
        assertEquals(0, raftCodeBlockSourceLineCount(""))
        assertEquals(1, raftCodeBlockSourceLineCount("\n"))
        assertEquals(1, raftCodeBlockSourceLineCount("\r\n"))
        assertEquals(1, raftCodeBlockSourceLineCount("\r"))
        assertEquals(1, raftCodeBlockSourceLineCount("val x = 1"))
        assertEquals(1, raftCodeBlockSourceLineCount("val x = 1\n"))
        assertEquals(3, raftCodeBlockSourceLineCount("a\nb\nc\n"))
        assertEquals(3, raftCodeBlockSourceLineCount("a\r\nb\r\nc\r\n"))
        assertEquals(4, raftCodeBlockSourceLineCount("a\nb\nc\n\n"))
        assertEquals(3, raftCodeBlockSourceLineCount("a\rb\nc"))
    }

    @Test
    fun codeBlockKeysKeepIdenticalBlocksIndependentAndEvictLruAtLimit() {
        val k1 = raftCodeBlockCollapseKey("m1", "", "0", "println(1)\n")
        val k2 = raftCodeBlockCollapseKey("m1", "", "42", "println(1)\n")
        val k3 = raftCodeBlockCollapseKey("m1", "orig", "0", "println(1)\n")
        assertTrue(k1 != k2 && k1 != k3 && k2 != k3)

        val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = true, initialCompactMode = false)
        controller.setCodeBlockExpanded(k1, true)
        assertTrue(controller.isCodeBlockExpanded(k1))
        assertFalse(controller.isCodeBlockExpanded(k2))

        val keys = (1..(RaftCodeBlockExpansionCacheLimit + 5)).map { idx ->
            raftCodeBlockCollapseKey("m-lru-$idx", "", "$idx", "line $idx")
        }
        keys.forEach { key ->
            controller.setCodeBlockExpanded(key, true)
            controller.registerExpandedOverflowingChild(key.substringBefore(':'), key)
        }
        assertEquals(RaftCodeBlockExpansionCacheLimit, controller.expandedCodeBlockCountForTest())
        assertFalse(controller.isCodeBlockExpanded(keys.first()))
        assertEquals(0, controller.suppressedChildCount("m-lru-1"), "LRU eviction must prune child suppression too")
        assertTrue(controller.isCodeBlockExpanded(keys.last()))
        assertEquals(1, controller.suppressedChildCount("m-lru-${RaftCodeBlockExpansionCacheLimit + 5}"))
    }

    @Test
    fun suppressedMeasurementDoesNotLatchHysteresisBandMessage() {
        val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = true, initialCompactMode = false)
        controller.onViewportMeasured(
            width = 390,
            height = 900,
            defaultMaxPx = 600,
            compactMaxPx = 320,
            codeBlockMaxPx = 360,
            minFloorPx = 160,
            minSafeFloorPx = 48,
            toggleReservePx = 28,
        )
        // 620px sits inside the 48px hysteresis band above 600px -> NOT collapsible initially.
        assertFalse(controller.recordMeasurement("m-hyst", "m-hyst:v1", contentHeightPx = 620, minHiddenPx = 48))
        // Inner code block expands -> message grows to 1400px while suppressed -> must NOT latch collapsibleKeys.
        controller.recordSuppressedMeasurement("m-hyst", contentHeightPx = 1400)
        assertFalse(controller.isCollapsible("m-hyst:v1"))
        // Inner code block collapses back -> 620px still does not spuriously fold to hide 20px.
        assertFalse(controller.recordMeasurement("m-hyst", "m-hyst:v1", contentHeightPx = 620, minHiddenPx = 48))
    }

    @Test
    fun degradedQuoteReplyIsolatesIntoDegradedQuoteBlockWhenRequested() {
        val body = "Before\n\n> ```kotlin\n> val x = 1\n> ```\n> msg=deadbeef\n\nAfter"
        val segments = parseThreadQuoteRenderSegments(body)
        val isolated =
            threadQuoteReplyBlocksFromRenderSegments(
                segments = segments,
                resolvedQuotes = emptyMap(),
                isolateDegradedQuotes = true,
            )
        assertTrue(isolated.any { it is ThreadQuoteReplyBlock.DegradedQuote })
        val degraded = isolated.filterIsInstance<ThreadQuoteReplyBlock.DegradedQuote>().single()
        assertTrue(degraded.markdown.contains("val x = 1"))
    }

    @Test
    fun collapsingOuterMessageSynchronouslyCollapsesChildCodeBlocksAndClearsSuppression() {
        val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = true, initialCompactMode = false)
        val k1 = raftCodeBlockCollapseKey("m1", "", "0", "code1")
        val k2 = raftCodeBlockCollapseKey("m1", "", "100", "code2")
        val other = raftCodeBlockCollapseKey("m2", "", "0", "code-other")

        controller.setExpanded("m1", true)
        controller.setCodeBlockExpanded(k1, true)
        controller.setCodeBlockExpanded(k2, true)
        controller.setCodeBlockExpanded(other, true)
        controller.registerExpandedOverflowingChild("m1", k1)
        controller.registerExpandedOverflowingChild("m1", k2)
        assertEquals(2, controller.suppressedChildCount("m1"))
        val genBefore = controller.collapseGeneration("m1")

        // Unregistering one non-overflowing block immediately drops count to 1.
        controller.unregisterExpandedOverflowingChild("m1", k2)
        assertEquals(1, controller.suppressedChildCount("m1"))

        // Collapsing outer message synchronously collapses all child code blocks of m1 only.
        controller.setExpanded("m1", false)
        assertFalse(controller.isExpanded("m1"))
        assertFalse(controller.isCodeBlockExpanded(k1))
        assertFalse(controller.isCodeBlockExpanded(k2))
        assertTrue(controller.isCodeBlockExpanded(other))
        assertEquals(0, controller.suppressedChildCount("m1"))
        assertEquals(genBefore + 1, controller.collapseGeneration("m1"))

        // Editing content key prunes stale child registrations without collapsing other messages.
        controller.syncMessageContentKey("m3", "m3:v1")
        controller.registerExpandedOverflowingChild("m3", raftCodeBlockCollapseKey("m3", "", "0", "x"))
        assertEquals(1, controller.suppressedChildCount("m3"))
        controller.syncMessageContentKey("m3", "m3:v2")
        assertEquals(0, controller.suppressedChildCount("m3"))
    }

    @Test
    fun codeBlockCollapseScrollPlanAlignsOnlyCodeBlockTopWithoutJumpingToMessageTop() {
        // 2700px enclosing message: 1200px prose + 1500px expanded code block.
        // Message top is -1600px, code block top is -400px, bottom is +1100px in 800px viewport.
        // Reversed list: rawItemOffsetBefore = 800 - 1100 = -300. Shrinking 1500 -> 360 (shrink = 1140).
        val reversedAbove =
            raftCodeBlockCollapseScrollPlan(
                reverseLayout = true,
                forwardIndex = 5,
                totalItemsCount = 10,
                itemTopBefore = -1600,
                rawItemOffsetBefore = -300,
                codeBlockTopBefore = -400,
                heightShrinkPx = 1140,
            )
        // Shifts row down by +400 -> message top lands at -1200 (so code block top lands at 0, NOT message top!).
        assertEquals(-1200, reversedAbove.desiredTop)
        assertEquals(RaftLongMessageRawScrollRequest(rawIndex = 4, scrollOffset = -440), reversedAbove.rawScrollRequest)

        // Forward list: same scenario -> requestScrollToItem(5, scrollOffset = 1200).
        val forwardAbove =
            raftCodeBlockCollapseScrollPlan(
                reverseLayout = false,
                forwardIndex = 5,
                totalItemsCount = 10,
                itemTopBefore = -1600,
                rawItemOffsetBefore = -1600,
                codeBlockTopBefore = -400,
                heightShrinkPx = 1140,
            )
        assertEquals(-1200, forwardAbove.desiredTop)
        assertEquals(RaftLongMessageRawScrollRequest(rawIndex = 5, scrollOffset = 1200), forwardAbove.rawScrollRequest)

        // Code block top already inside viewport (+120px): keep row & code block top stationary.
        val forwardVisible =
            raftCodeBlockCollapseScrollPlan(
                reverseLayout = false,
                forwardIndex = 5,
                totalItemsCount = 10,
                itemTopBefore = -200,
                rawItemOffsetBefore = -200,
                codeBlockTopBefore = 120,
                heightShrinkPx = 1140,
            )
        assertEquals(-200, forwardVisible.desiredTop)
        assertNull(forwardVisible.rawScrollRequest)
    }

    @Test
    fun stickyCollapseTargetArbitrationShowsSingleWinnerOnlyWhileStraddlingViewportBottom() {
        val noop = {}
        val outer =
            RaftStickyCollapseCandidate(
                targetKey = "msg:m1",
                messageId = "m1",
                isCodeBlock = false,
                alignEnd = false,
                topY = 100f,
                bottomY = 1200f,
                startX = 72f,
                endX = 370f,
                onCollapse = noop,
            )
        val inner =
            RaftStickyCollapseCandidate(
                targetKey = "code:m1:0",
                messageId = "m1",
                isCodeBlock = true,
                alignEnd = false,
                topY = 200f,
                bottomY = 1100f,
                startX = 72f,
                endX = 370f,
                onCollapse = noop,
            )

        // Outer always wins over inner code block when both straddle viewport bottom (800px).
        val winner =
            selectStickyCollapseTarget(
                candidates = listOf(inner, outer),
                viewportLeftPx = 16f,
                viewportWidthPx = 390f,
                effectiveViewportBottomPx = 800f,
                stickyBarHeightPx = 32f,
            )
        assertEquals("msg:m1", winner?.targetKey)
        assertEquals(56, winner?.startOffsetPx)

        // Inner wins when outer is not registered.
        val innerWinner =
            selectStickyCollapseTarget(
                candidates = listOf(inner),
                viewportLeftPx = 16f,
                viewportWidthPx = 390f,
                effectiveViewportBottomPx = 800f,
                stickyBarHeightPx = 32f,
            )
        assertEquals("code:m1:0", innerWinner?.targetKey)

        // Hidden once the in-flow Collapse toggle rises inside viewport bottom.
        val unpinned =
            selectStickyCollapseTarget(
                candidates = listOf(outer.copy(bottomY = 790f)),
                viewportLeftPx = 16f,
                viewportWidthPx = 390f,
                effectiveViewportBottomPx = 800f,
                stickyBarHeightPx = 32f,
            )
        assertNull(unpinned)

        // Hidden when expanded block sits below the bar's pin ceiling (not yet visible above bar).
        val belowViewport =
            selectStickyCollapseTarget(
                candidates = listOf(outer.copy(topY = 780f, bottomY = 1400f)),
                viewportLeftPx = 16f,
                viewportWidthPx = 390f,
                effectiveViewportBottomPx = 800f,
                stickyBarHeightPx = 32f,
            )
        assertNull(belowViewport)
    }

    @Test
    fun russianCodeBlockLineCountPluralsSelectOneFewManyForms() {
        val forms =
            parseRaftPluralForms(
                """
                {
                  "markdown_code_block_show_all_lines": {
                    "one": "Показать все %1${'$'}d строку",
                    "few": "Показать все %1${'$'}d строки",
                    "many": "Показать все %1${'$'}d строк",
                    "other": "Показать все %1${'$'}d строки"
                  }
                }
                """.trimIndent()
            )
        assertEquals("Показать все 1 строку", raftPluralFormFor(forms, "ru", "markdown_code_block_show_all_lines_one", listOf(1)))
        assertEquals("Показать все 21 строку", raftPluralFormFor(forms, "ru", "markdown_code_block_show_all_lines_other", listOf(21)))
        assertEquals("Показать все 2 строки", raftPluralFormFor(forms, "ru", "markdown_code_block_show_all_lines_other", listOf(2)))
        assertEquals("Показать все 24 строки", raftPluralFormFor(forms, "ru", "markdown_code_block_show_all_lines_other", listOf(24)))
        assertEquals("Показать все 5 строк", raftPluralFormFor(forms, "ru", "markdown_code_block_show_all_lines_other", listOf(5)))
        assertEquals("Показать все 11 строк", raftPluralFormFor(forms, "ru", "markdown_code_block_show_all_lines_other", listOf(11)))
        assertEquals("Показать все 60 строк", raftPluralFormFor(forms, "ru", "markdown_code_block_show_all_lines_other", listOf(60)))
    }

    /** The global switch stored ON (no revision bump), as a person who turned collapsing on has it. */
    private fun globalOnStore() = InMemoryRaftKeyValueStore(mapOf(GlobalCollapseKey to "true"))
}

/** Persisted key of the global switch (unchanged since the old implementation). */
private const val GlobalCollapseKey = "chatLayout:long_message_collapse_enabled"
