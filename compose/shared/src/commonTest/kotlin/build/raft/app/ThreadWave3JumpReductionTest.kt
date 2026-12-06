@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import build.raft.app.data.APP_LINK_READ_MODE_V1
import build.raft.app.data.AppLinkBatchRead
import build.raft.app.data.AppLinkCardReadRequestBody
import build.raft.app.data.AppLinkCardView
import build.raft.app.data.AppLinkPreviewResourceSpec
import build.raft.app.data.AppLinkResult
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.ArtifactSummaryAnswer
import build.raft.app.data.ArtifactSummaryResourceSpec
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.InMemoryRaftOfflineResourceRows
import build.raft.app.data.RaftAppLinkPreviewApi
import build.raft.app.data.RaftArtifactSummariesApi
import build.raft.app.data.RaftOfflineResourceCache
import build.raft.app.data.SharedAppLinkPreviewStore
import build.raft.app.data.SharedArtifactSummaryStore
import build.raft.app.data.answersFor
import build.raft.app.data.appLinkBatchReadMode
import build.raft.app.data.appLinkCardReadLocale
import build.raft.app.data.appLinkReadScope
import build.raft.app.data.appLinkViewerKey
import build.raft.app.data.messageView
import build.raft.app.thread.LazyViewportAnchorFallback
import build.raft.app.thread.LazyViewportAnchorPlacement
import build.raft.app.thread.LazyViewportAnchorTarget
import build.raft.app.thread.LazyViewportIntent
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.thread.ThreadMessageDeliverySent
import build.raft.app.thread.ThreadReadingAnchorKeeper
import build.raft.app.thread.ThreadReadingAnchorLayout
import build.raft.app.thread.ThreadReadingAnchorRow
import build.raft.app.thread.prewarmThreadDurableMessageCards
import build.raft.app.thread.selectDurableCardPrewarmMessages
import build.raft.app.thread.shouldDispatchMessageItemHeightChange
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadWave3JumpReductionTest {
    private fun uuid(index: Int): String {
        val hex = index.toString(16).padStart(12, '0')
        return "00000000-0000-4000-8000-$hex"
    }

    private fun message(
        id: String,
        body: String,
        deletedAt: String? = null,
        deliveryState: String = ThreadMessageDeliverySent,
    ) = RaftThreadMessageItem(
        id = id,
        authorId = "user-1",
        authorName = "Alice",
        body = body,
        deletedAt = deletedAt,
        deliveryState = deliveryState,
    )

    @Test
    fun shouldDispatchMessageItemHeightChangeSkipsOnlyGuaranteedReverseLayoutOwners() {
        val exactAnchored =
            LazyViewportIntent.Anchored(
                target = LazyViewportAnchorTarget.Message("m1"),
                offset = 40,
                layoutGeneration = 1L,
                placement = LazyViewportAnchorPlacement.ExactOffset,
                fallback = LazyViewportAnchorFallback.Free,
            )
        val stableAnchored = exactAnchored.copy(target = LazyViewportAnchorTarget.StableItem("header"))
        val focusedAnchored = exactAnchored.copy(placement = LazyViewportAnchorPlacement.Focused)
        val renderedBottomAnchored = exactAnchored.copy(placement = LazyViewportAnchorPlacement.RenderedBottom)
        val focusedThreadRepliesAnchored = exactAnchored.copy(placement = LazyViewportAnchorPlacement.FocusedThreadReplies)

        // Forward list always keeps HeightChange replays.
        assertTrue(shouldDispatchMessageItemHeightChange(false, LazyViewportIntent.FollowingLatest, atRenderedBottom = true, readingAnchorOwns = false, readingAnchorHoldsTarget = true))
        assertTrue(shouldDispatchMessageItemHeightChange(false, exactAnchored, atRenderedBottom = false, readingAnchorOwns = true, readingAnchorHoldsTarget = true))
        assertTrue(shouldDispatchMessageItemHeightChange(false, LazyViewportIntent.UserDragging, atRenderedBottom = false, readingAnchorOwns = false, readingAnchorHoldsTarget = false))

        // Reversed list: FollowingLatest skips once pinned at rendered bottom, still replays if not at bottom.
        assertFalse(shouldDispatchMessageItemHeightChange(true, LazyViewportIntent.FollowingLatest, atRenderedBottom = true, readingAnchorOwns = false))
        assertTrue(shouldDispatchMessageItemHeightChange(true, LazyViewportIntent.FollowingLatest, atRenderedBottom = false, readingAnchorOwns = false))

        // Reversed list: UserDragging skips no-op state churn.
        assertFalse(shouldDispatchMessageItemHeightChange(true, LazyViewportIntent.UserDragging, atRenderedBottom = false, readingAnchorOwns = false))

        // Reversed list: ExactOffset / PinnedTop skip ONLY when keeper owns AND holds target on this unscrolled pass.
        assertFalse(shouldDispatchMessageItemHeightChange(true, exactAnchored, atRenderedBottom = false, readingAnchorOwns = true, readingAnchorHoldsTarget = true))
        assertTrue(shouldDispatchMessageItemHeightChange(true, exactAnchored, atRenderedBottom = false, readingAnchorOwns = true, readingAnchorHoldsTarget = false))
        assertTrue(shouldDispatchMessageItemHeightChange(true, exactAnchored, atRenderedBottom = false, readingAnchorOwns = false, readingAnchorHoldsTarget = true))
        assertFalse(shouldDispatchMessageItemHeightChange(true, LazyViewportIntent.PinnedTop, atRenderedBottom = false, readingAnchorOwns = true, readingAnchorHoldsTarget = true))
        assertTrue(shouldDispatchMessageItemHeightChange(true, LazyViewportIntent.PinnedTop, atRenderedBottom = false, readingAnchorOwns = true, readingAnchorHoldsTarget = false))

        // StableItem anchors and non-settled focus placements always keep HeightChange replays.
        assertTrue(shouldDispatchMessageItemHeightChange(true, stableAnchored, atRenderedBottom = false, readingAnchorOwns = true, readingAnchorHoldsTarget = true))
        assertTrue(shouldDispatchMessageItemHeightChange(true, focusedAnchored, atRenderedBottom = false, readingAnchorOwns = true, readingAnchorHoldsTarget = true))
        assertTrue(shouldDispatchMessageItemHeightChange(true, renderedBottomAnchored, atRenderedBottom = false, readingAnchorOwns = true, readingAnchorHoldsTarget = true))
        assertTrue(shouldDispatchMessageItemHeightChange(true, focusedThreadRepliesAnchored, atRenderedBottom = false, readingAnchorOwns = true, readingAnchorHoldsTarget = true))
    }

    @Test
    fun readingAnchorKeeperCanHoldTargetChecksUnscrolledFrameAndTargetVisibility() {
        val keeper = ThreadReadingAnchorKeeper()
        val initialLayout =
            ThreadReadingAnchorLayout(
                rawFirstKey = "bottom",
                rawFirstOffset = 0,
                viewportSize = 800,
                beforePadding = 0,
                afterPadding = 0,
                rows =
                    listOf(
                        ThreadReadingAnchorRow(key = "m1", messageId = "m1", rawIndex = 2, rawOffset = 200, top = 40),
                        ThreadReadingAnchorRow(key = "m2", messageId = "m2", rawIndex = 1, rawOffset = 50, top = 200),
                    ),
            )
        // Before first pass, keeper holds no frame.
        assertFalse(keeper.canHoldTargetOnLayout(initialLayout, "m1"))

        keeper.afterLayout(initialLayout, owns = true, preferredMessageId = "m1")
        // Same unscrolled frame + target still visible -> true.
        val grewBelow =
            initialLayout.copy(
                rows =
                    listOf(
                        ThreadReadingAnchorRow(key = "m1", messageId = "m1", rawIndex = 2, rawOffset = 260, top = -20),
                        ThreadReadingAnchorRow(key = "m2", messageId = "m2", rawIndex = 1, rawOffset = 50, top = 140),
                    ),
            )
        assertTrue(keeper.canHoldTargetOnLayout(grewBelow, "m1"))
        // Different target key -> false.
        assertFalse(keeper.canHoldTargetOnLayout(grewBelow, "m2"))
        // Target pushed off-screen -> false (must allow HeightChange recovery).
        val pushedOffScreen = grewBelow.copy(rows = listOf(grewBelow.rows[1]))
        assertFalse(keeper.canHoldTargetOnLayout(pushedOffScreen, "m1"))
        // Simultaneous scroll / viewport resize -> false (keeper sees unscrolled == false).
        assertFalse(keeper.canHoldTargetOnLayout(grewBelow.copy(rawFirstOffset = 12), "m1"))
        assertFalse(keeper.canHoldTargetOnLayout(grewBelow.copy(viewportSize = 760), "m1"))
    }

    @Test
    fun selectDurableCardPrewarmMessagesPrioritizesFocusedNeighborsNewestAndOriginWithinCap() {
        val msgs =
            (0..20).map { i ->
                message(uuid(i), "See https://example.test/item/$i")
            } + listOf(
                message("not-a-uuid", "https://example.test/skip-non-uuid"),
                message(uuid(90), "plain text without link"),
                message(uuid(91), "https://example.test/retracted", deletedAt = "2026-12-05T00:00:00Z"),
                message(uuid(92), "https://example.test/sending", deliveryState = ThreadMessageDeliverySending),
            )
        val origin = message(uuid(99), "Origin https://example.test/origin")
        val payload =
            RaftThreadScreenPayload(
                focusedMessageId = uuid(3),
                originMessage = origin,
                messages = msgs,
            )

        val selected = selectDurableCardPrewarmMessages(payload, maxMessages = 8)
        assertEquals(8, selected.size)
        // Focused message (3) and its +-2 neighbors (1..5) come first, then newest (20, 19, 18).
        assertEquals(
            listOf(uuid(1), uuid(2), uuid(3), uuid(4), uuid(5), uuid(20), uuid(19), uuid(18)),
            selected.map { it.first },
        )

        // When under cap, originMessage is also included.
        val smallPayload =
            RaftThreadScreenPayload(
                originMessage = origin,
                messages = listOf(msgs[0], msgs.last()),
            )
        val smallSelected = selectDurableCardPrewarmMessages(smallPayload, maxMessages = 8)
        assertEquals(listOf(uuid(0), uuid(99)), smallSelected.map { it.first })
    }

    @Test
    fun prewarmThreadDurableMessageCardsHydratesCachedAppLinksAndArtifactsBeforeFrame1WithoutNetwork() = runTest(StandardTestDispatcher()) {
        val serverId = "srv-1"
        val userId = "user-1"
        val viewerKey = appLinkViewerKey(userId, serverId)
        val msgLinkId = uuid(1)
        val msgArtifactId = uuid(2)
        val appLinkBody = "PR https://alpha.example.test/pr/42"
        val artifactBody = "Report https://app.raft.build/artifacts/pt_wave3"
        val localeTag = "en"
        val mode = appLinkBatchReadMode(appLinkCardReadLocale(localeTag))

        val rows = InMemoryRaftOfflineResourceRows()
        val offline = RaftOfflineResourceCache(rows, environmentId = { "https://api.example" }, scope = backgroundScope)
        val appLinkResource = offline.resource(AppLinkPreviewResourceSpec)
        val artifactResource = offline.resource(ArtifactSummaryResourceSpec)

        val v3CardJson =
            """{"items":[{"kind":"v3","url":"https://alpha.example.test/pr/42","app":{"id":"a1","name":"Alpha","icon":null},""" +
                """"preview":{"version":3,"items":[{"type":"card","placement":"block","title":"PR 42","card_revision":"cr-1","business_revision":"br-1","card":{"root":"r","elements":{"r":{"type":"Text","props":{"text":"Ready"}}}}}]},""" +
                """"ticket":"t-1","actions":[]}],"prompts":[]}"""
        var seedAppLinkCalls = 0
        val seedAppLinkApi =
            object : RaftAppLinkPreviewApi {
                override suspend fun readPreviews(messageId: String, serverId: String) = HomeNetworkResponse(200, """{"previews":[]}""")
                override suspend fun readLinkCards(messageId: String, serverId: String, body: AppLinkCardReadRequestBody): HomeNetworkResponse {
                    seedAppLinkCalls += 1
                    return HomeNetworkResponse(200, v3CardJson)
                }
                override suspend fun allow(appId: String, serverId: String) = HomeNetworkResponse(200, "{}")
                override suspend fun decline(appId: String, serverId: String) = HomeNetworkResponse(200, "{}")
            }
        val artifactSummaryCardJson =
            """{"id":"pt_wave3","url":"https://app.raft.build/artifacts/pt_wave3","title":"Wave 3 Report","description":null,"kind":"html",""" +
                """"facts":{"sizeBytes":2048,"fileCount":1,"pages":1},"preview":{"kind":"excerpt","text":"Stable frame 1"},""" +
                """"version":1,"pinned":false,"latestVersion":1,""" +
                """"author":{"type":"agent","id":"a1","name":"reef","displayName":"Reef","avatarUrl":null},""" +
                """"createdAt":"2026-12-05T00:00:00.000Z","updatedAt":"2026-12-05T01:00:00.000Z","commentCount":0,""" +
                """"home":{"kind":"conversation","conversation":{"id":"c1","name":"proj-mobile","type":"channel"}}}"""
        val seedArtifactApi =
            object : RaftArtifactSummariesApi {
                override suspend fun summaries(serverId: String, targets: List<ArtifactLinkTarget>): HomeNetworkResponse =
                    HomeNetworkResponse(
                        200,
                        """{"kind":"artifact","summaries":[{"ref":{"id":"pt_wave3"},"ok":true,"summary":$artifactSummaryCardJson}]}""",
                    )
            }

        // Warm disk cache from previous session.
        val seedAppStore =
            SharedAppLinkPreviewStore(
                api = seedAppLinkApi,
                scope = backgroundScope,
                offlineResource = appLinkResource,
                currentAccountId = { userId },
            )
        val batch = AppLinkBatchRead(AppLinkCardView.create(), locale = appLinkCardReadLocale(localeTag))
        seedAppStore.read(viewerKey, serverId, msgLinkId, appLinkBody, "conv-1", batch = batch)
        runCurrent()
        assertEquals(1, seedAppLinkCalls)

        val seedArtifactStore =
            SharedArtifactSummaryStore(
                api = seedArtifactApi,
                scope = backgroundScope,
                nowMillis = { testScheduler.currentTime },
                offlineResource = artifactResource,
                currentAccountId = { userId },
            )
        seedArtifactStore.request(serverId, listOf(ArtifactLinkTarget("pt_wave3")))
        advanceTimeBy(100)
        assertIs<ArtifactSummaryAnswer.Ok>(seedArtifactStore.state.value.answersFor(serverId, listOf(ArtifactLinkTarget("pt_wave3")))["pt_wave3"])

        // Cold-start session: network must NOT be called during prewarmFromDisk.
        var coldNetworkCalls = 0
        val coldAppLinkApi =
            object : RaftAppLinkPreviewApi {
                override suspend fun readPreviews(messageId: String, serverId: String): HomeNetworkResponse {
                    coldNetworkCalls += 1
                    return HomeNetworkResponse(500, "{}")
                }
                override suspend fun readLinkCards(messageId: String, serverId: String, body: AppLinkCardReadRequestBody): HomeNetworkResponse {
                    coldNetworkCalls += 1
                    return HomeNetworkResponse(500, "{}")
                }
                override suspend fun allow(appId: String, serverId: String) = HomeNetworkResponse(200, "{}")
                override suspend fun decline(appId: String, serverId: String) = HomeNetworkResponse(200, "{}")
            }
        val coldArtifactApi =
            object : RaftArtifactSummariesApi {
                override suspend fun summaries(serverId: String, targets: List<ArtifactLinkTarget>): HomeNetworkResponse {
                    coldNetworkCalls += 1
                    return HomeNetworkResponse(500, "{}")
                }
            }
        val coldAppStore =
            SharedAppLinkPreviewStore(
                api = coldAppLinkApi,
                scope = backgroundScope,
                offlineResource = appLinkResource,
                currentAccountId = { userId },
            )
        val coldArtifactStore =
            SharedArtifactSummaryStore(
                api = coldArtifactApi,
                scope = backgroundScope,
                nowMillis = { testScheduler.currentTime },
                offlineResource = artifactResource,
                currentAccountId = { userId },
            )

        val durablePayload =
            RaftThreadScreenPayload(
                messages = listOf(message(msgLinkId, appLinkBody), message(msgArtifactId, artifactBody)),
            )
        val provenance =
            ReplyCacheProvenance(
                environmentId = "https://api.example",
                principalId = userId,
                serverId = serverId,
                generation = 1L,
            )

        prewarmThreadDurableMessageCards(
            appLinkPreviewStore = coldAppStore,
            artifactSummaryStore = coldArtifactStore,
            appHosts = listOf("app.raft.build"),
            artifactsEnabled = true,
            provenance = provenance,
            payload = durablePayload,
            localeTag = localeTag,
        )

        assertEquals(0, coldNetworkCalls, "prewarm must read disk only with zero network calls")
        val appScope = appLinkReadScope(viewerKey, msgLinkId, appLinkBody, mode)
        val prewarmedEntry = coldAppStore.state.value.entries[appScope]
        assertTrue(prewarmedEntry != null && prewarmedEntry.staleFromDisk, "app-link entry must be prewarmed as staleFromDisk")
        val card = prewarmedEntry.results["https://alpha.example.test/pr/42"] as AppLinkResult.Card
        assertEquals("PR 42", card.title)
        val view = coldAppStore.state.value.messageView(viewerKey, msgLinkId, appLinkBody, "conv-1", mode = mode)
        assertTrue(view.wantsRead, "prewarmed staleFromDisk entry must still revalidate over network when mounted")

        val artifactAnswers = coldArtifactStore.state.value.answersFor(serverId, listOf(ArtifactLinkTarget("pt_wave3")))
        val ok = assertIs<ArtifactSummaryAnswer.Ok>(artifactAnswers["pt_wave3"])
        assertEquals("Wave 3 Report", ok.summary.title)
        assertEquals(Long.MIN_VALUE, coldArtifactStore.state.value.entries["$serverId\u0000pt_wave3"]?.expiresAtMillis)
        assertEquals(APP_LINK_READ_MODE_V1, "v1")
    }
}
