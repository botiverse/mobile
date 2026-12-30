package build.raft.app

import build.raft.app.data.ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY
import build.raft.app.data.ActivityArtifactHomeMetadata
import build.raft.app.data.ActivityGroupedEntry
import build.raft.app.data.ActivityObjectRow
import build.raft.app.data.InboxItem
import build.raft.app.data.RaftClientConfigAppHosts
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS
import build.raft.app.data.WireObjectActivityReviewTarget
import build.raft.app.data.WireObjectActivityTarget
import build.raft.app.data.WireObjectInboxActor
import build.raft.app.data.WireObjectInboxEvent
import build.raft.app.data.WireObjectInboxHome
import build.raft.app.data.WireObjectInboxItem
import build.raft.app.data.WireObjectInboxPreview
import build.raft.app.data.WireObjectUnreadParts
import build.raft.app.data.activityArtifactCommentExcerpt
import build.raft.app.data.activityObjectRowKey
import build.raft.app.data.combinedUnreadCount
import build.raft.app.data.countedReviewCommentsOrNull
import build.raft.app.data.extractLatestMessageArtifactIds
import build.raft.app.data.groupActivityListWithPins
import build.raft.app.data.parseActivityObjectInboxItem
import build.raft.app.data.resolveEffectiveActivityArtifactTreeFlag
import build.raft.app.data.shouldShowAttachedArtifact
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMutationResult
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActivityArtifactTreeTest {
    private fun channelRow(
        id: String,
        name: String = id,
        lastMessageAt: String = "2026-07-01T10:00:00.000Z",
        unreadCount: Int = 0,
        latestMessageArtifactIds: List<String> = emptyList(),
    ): InboxItem =
        InboxItem(
            key = "channel:$id",
            kind = InboxItemKind.Channel,
            channelId = ChannelId(id),
            channelName = name,
            channelKind = ConversationKind.Channel,
            unreadCount = unreadCount,
            lastMessageId = MessageId("m-$id"),
            lastMessageAt = lastMessageAt,
            latestActivityAt = lastMessageAt,
            latestMessageArtifactIds = latestMessageArtifactIds,
        )

    private fun dmRow(
        id: String,
        peerName: String = "Milo",
        lastMessageAt: String = "2026-07-01T10:00:00.000Z",
        unreadCount: Int = 0,
        latestMessageArtifactIds: List<String> = emptyList(),
    ): InboxItem =
        InboxItem(
            key = "dm:$id",
            kind = InboxItemKind.DirectMessage,
            channelId = ChannelId(id),
            channelName = peerName,
            channelKind = ConversationKind.DirectMessage,
            unreadCount = unreadCount,
            lastMessageId = MessageId("m-$id"),
            lastMessageAt = lastMessageAt,
            latestActivityAt = lastMessageAt,
            latestMessageArtifactIds = latestMessageArtifactIds,
        )

    private fun threadRow(
        threadId: String,
        parentChannelId: String,
        isFollowing: Boolean = true,
        latestActivityAt: String = "2026-07-01T10:00:00.000Z",
        unreadCount: Int = 0,
        latestMessageArtifactIds: List<String> = emptyList(),
    ): InboxItem =
        InboxItem(
            key = "thread:$threadId",
            kind = InboxItemKind.Thread,
            channelId = ChannelId(threadId),
            channelName = "Thread $threadId",
            parentChannelId = ChannelId(parentChannelId),
            threadChannelId = ChannelId(threadId),
            isFollowing = isFollowing,
            unreadCount = unreadCount,
            lastMessageAt = latestActivityAt,
            latestActivityAt = latestActivityAt,
            latestMessageArtifactIds = latestMessageArtifactIds,
        )

    private fun artifactRow(
        objectId: String,
        title: String = "Spec $objectId",
        homeKind: String = "channel",
        homeChannelId: String? = "c1",
        homeLabel: String? = "#c1",
        homePeerDisplayName: String? = null,
        homeThreadChannelId: String? = null,
        unreadCount: Int = 1,
        hasMention: Boolean = false,
        eventKind: String = "comment",
        eventAt: String = "2026-07-01T10:05:00.000Z",
        previewText: String? = "Looks good",
        previewImages: Int? = null,
        targetReviewId: String? = null,
        targetReviewComments: Int? = null,
        unreadComments: Int? = null,
        doneFrontierSeq: String = "10",
    ): InboxItem {
        val key = activityObjectRowKey("artifact", objectId)
        return InboxItem(
            key = key,
            kind = InboxItemKind.Object,
            channelId = ChannelId(key),
            channelName = title,
            unreadCount = unreadCount,
            hasMention = hasMention,
            lastMessageAt = eventAt,
            latestActivityAt = eventAt,
            activityObject =
                ActivityObjectRow(
                    objectKind = "artifact",
                    objectId = objectId,
                    title = title,
                    artifactKind = "markdown",
                    latestVersion = 2,
                    homeKind = homeKind,
                    homeLabel = homeLabel,
                    homeChannelId = homeChannelId,
                    homePeerDisplayName = homePeerDisplayName,
                    homeThreadChannelId = homeThreadChannelId,
                    eventKind = eventKind,
                    reason = if (hasMention) "mentioned" else "following",
                    actorType = "user",
                    actorId = "u-vera",
                    actorName = "Vera",
                    eventAt = eventAt,
                    previewText = previewText,
                    previewImages = previewImages,
                    targetReviewId = targetReviewId,
                    targetReviewComments = targetReviewComments,
                    unreadComments = unreadComments,
                    doneFrontierSeq = doneFrontierSeq,
                ),
        )
    }

    @Test
    fun featureFlagRegisteredDefaultOffAndSupportsDiagnosticOverride() {
        assertEquals("activity_artifact_tree_v0", ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY)
        assertTrue(ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertEquals(REGISTERED_SERVER_FEATURE_FLAG_KEYS.distinct(), REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        var now = 1_000L
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { now },
                readStateController = ReadStateV1DiagnosticOverrideController { now },
            )
        assertTrue(ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY in registry.supportedKeys)
        assertFalse(resolveEffectiveActivityArtifactTreeFlag(null, registry, "srv-1"))

        registry.configureEntitlement(true)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        assertTrue(resolveEffectiveActivityArtifactTreeFlag(null, registry, "srv-1"))

        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertFalse(resolveEffectiveActivityArtifactTreeFlag(null, registry, "srv-1"))
    }

    @Test
    fun extractLatestMessageArtifactIdsDedupesSkipsCodeSpansAndUsesClientConfigHosts() {
        val body =
            """
            Check https://app.raft.build/artifacts/pt_11111111-1111-1111-1111-111111111111 and
            [second](https://app.raft.build/artifacts/pt_22222222-2222-2222-2222-222222222222) and
            duplicate https://app.raft.build/artifacts/pt_11111111-1111-1111-1111-111111111111
            but ignore `https://app.raft.build/artifacts/pt_33333333-3333-3333-3333-333333333333`
            and https://example.com/artifacts/pt_44444444-4444-4444-4444-444444444444.
            """.trimIndent()
        assertEquals(
            listOf(
                "pt_11111111-1111-1111-1111-111111111111",
                "pt_22222222-2222-2222-2222-222222222222",
            ),
            extractLatestMessageArtifactIds(body),
        )
        assertEquals(emptyList(), extractLatestMessageArtifactIds(null))
        assertEquals(emptyList(), extractLatestMessageArtifactIds("plain message without links"))

        // Default merges RaftClientConfigAppHosts.current so staging / custom hosts resolve live.
        val previousHosts = RaftClientConfigAppHosts.current
        try {
            RaftClientConfigAppHosts.publish(listOf("app-staging.raft.build"))
            assertEquals(
                listOf("pt_55555555-5555-5555-5555-555555555555"),
                extractLatestMessageArtifactIds(
                    "See https://app-staging.raft.build/artifacts/pt_55555555-5555-5555-5555-555555555555",
                ),
            )
        } finally {
            RaftClientConfigAppHosts.publish(previousHosts)
        }
    }

    @OptIn(RaftCoreInternalApi::class)
    @Test
    fun parseActivityObjectInboxItemReadsTreeFieldsAndCommentExcerptRules() {
        val wire =
            WireObjectInboxItem(
                objectKind = "artifact",
                objectId = "pt_aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
                home =
                    WireObjectInboxHome(
                        kind = "dm",
                        label = "@Milo",
                        channelId = "dm-1",
                        peerDisplayName = "Milo Lin",
                        threadChannelId = "thread-9",
                    ),
                latestEvent =
                    WireObjectInboxEvent(
                        eventKind = "version",
                        reason = "following",
                        actor = WireObjectInboxActor(type = "agent", id = "a-1", name = "Remy"),
                        at = "2026-07-01T10:15:00.000Z",
                    ),
                preview =
                    WireObjectInboxPreview(
                        text = "Section 3 fixed",
                        author = WireObjectInboxActor(type = "user", id = "u-2", name = "Vera"),
                        images = 2,
                    ),
                target =
                    WireObjectActivityTarget(
                        version = 4,
                        review = WireObjectActivityReviewTarget(id = "rev-1", comments = 3),
                    ),
                unreadCount = 2,
                unreadParts = WireObjectUnreadParts(versions = 1, comments = 1),
                hasMention = false,
                isFollowing = true,
                lastActivityAt = "2026-07-01T10:15:00.000Z",
                doneFrontierSeq = "42",
            )
        val parsed = parseActivityObjectInboxItem(wire)
        val obj = assertNotNull(parsed.activityObject)
        assertEquals("Milo Lin", obj.homePeerDisplayName)
        assertEquals("thread-9", obj.homeThreadChannelId)
        assertEquals("user", obj.previewAuthorType)
        assertEquals("u-2", obj.previewAuthorId)
        assertEquals("Vera", obj.previewAuthorName)
        assertEquals(2, obj.previewImages)
        assertEquals("rev-1", obj.targetReviewId)
        assertEquals(3, obj.targetReviewComments)
        assertEquals(1, obj.unreadVersions)
        assertEquals(1, obj.unreadComments)
        // Version row with unreadComments > 0 surfaces the comment excerpt with preview author.
        val excerpt = assertNotNull(parsed.activityArtifactCommentExcerpt())
        assertEquals("Section 3 fixed", excerpt.text)
        assertEquals(2, excerpt.imagesCount)
        assertEquals("Vera", excerpt.authorName)

        // Review row with counted review comments suppresses free-form excerpt in favor of counted summary.
        val countedReview =
            artifactRow(
                objectId = "pt_rev",
                eventKind = "review",
                previewText = "Ignored excerpt",
                targetReviewId = "rev-9",
                targetReviewComments = 4,
            )
        assertEquals(4, countedReview.activityObject?.countedReviewCommentsOrNull())
        assertNull(countedReview.activityArtifactCommentExcerpt())
    }

    @Test
    fun groupActivityListFlagOffAndArtifactsFilterStayFlat() {
        val ch = channelRow("c1", lastMessageAt = "2026-07-01T10:00:00.000Z")
        val art = artifactRow("pt_1", homeKind = "channel", homeChannelId = "c1", eventAt = "2026-07-01T10:05:00.000Z")

        val offResult =
            groupActivityListWithPins(
                items = listOf(ch, art),
                enabled = false,
                isArtifactsFilter = false,
                openItemKey = null,
                isChannelMuted = { false },
            )
        assertEquals(2, offResult.entries.size)
        assertIs<ActivityGroupedEntry.Conversation>(offResult.entries[0])
        assertIs<ActivityGroupedEntry.StandaloneObject>(offResult.entries[1])

        val filterResult =
            groupActivityListWithPins(
                items = listOf(ch, art),
                enabled = true,
                isArtifactsFilter = true,
                openItemKey = null,
                isChannelMuted = { false },
            )
        assertEquals(2, filterResult.entries.size)
        assertIs<ActivityGroupedEntry.Conversation>(filterResult.entries[0])
        assertIs<ActivityGroupedEntry.StandaloneObject>(filterResult.entries[1])
    }

    @Test
    fun groupActivityListAttachesReadCollapseKeepsSortOrderAndHandlesHomesThreadsMutedAndPins() {
        val ch =
            channelRow(
                id = "c1",
                lastMessageAt = "2026-07-01T10:00:00.000Z",
                unreadCount = 0,
                latestMessageArtifactIds = listOf("pt_linked"),
            )
        val artLinkedRead =
            artifactRow(
                objectId = "pt_linked",
                homeKind = "channel",
                homeChannelId = "c1",
                unreadCount = 0,
                eventAt = "2026-07-01T10:02:00.000Z",
            )
        val artCollapsedRead =
            artifactRow(
                objectId = "pt_collapsed",
                homeKind = "channel",
                homeChannelId = "c1",
                unreadCount = 0,
                eventAt = "2026-07-01T10:30:00.000Z",
            )
        val artUnread =
            artifactRow(
                objectId = "pt_unread",
                homeKind = "channel",
                homeChannelId = "c1",
                unreadCount = 2,
                eventAt = "2026-07-01T10:10:00.000Z",
            )
        val followedThread = threadRow("t1", parentChannelId = "c1", isFollowing = true, latestActivityAt = "2026-07-01T09:00:00.000Z")
        val artInThread =
            artifactRow(
                objectId = "pt_thread",
                homeKind = "channel",
                homeChannelId = "c1",
                homeThreadChannelId = "t1",
                unreadCount = 1,
                eventAt = "2026-07-01T09:05:00.000Z",
            )
        val artInUnfollowedThread =
            artifactRow(
                objectId = "pt_orphan_thread",
                homeKind = "channel",
                homeChannelId = "c1",
                homeThreadChannelId = "t-missing",
                unreadCount = 1,
                eventAt = "2026-07-01T09:03:00.000Z",
            )
        val artMutedChannel =
            artifactRow(
                objectId = "pt_muted",
                homeKind = "channel",
                homeChannelId = "c-muted",
                unreadCount = 1,
                eventAt = "2026-07-01T09:02:00.000Z",
            )
        val artDoneDmRead =
            artifactRow(
                objectId = "pt_done_dm",
                homeKind = "dm",
                homeChannelId = "dm-done",
                homeLabel = "@Sam",
                homePeerDisplayName = "Sam",
                unreadCount = 0,
                eventAt = "2026-07-01T09:20:00.000Z",
            )
        val pinnedDm = dmRow("dm-pin", peerName = "Milo", lastMessageAt = "2026-07-01T08:00:00.000Z")
        val artOnPinnedDm =
            artifactRow(
                objectId = "pt_pin_dm",
                homeKind = "dm",
                homeChannelId = "dm-pin",
                homeLabel = "@Milo",
                unreadCount = 1,
                eventAt = "2026-07-01T10:25:00.000Z",
            )

        val result =
            groupActivityListWithPins(
                items =
                    listOf(
                        ch,
                        artUnread,
                        artLinkedRead,
                        artCollapsedRead,
                        followedThread,
                        artInThread,
                        artInUnfollowedThread,
                        artMutedChannel,
                        artDoneDmRead,
                        artOnPinnedDm,
                    ),
                pinnedItems = listOf(pinnedDm),
                enabled = true,
                isArtifactsFilter = false,
                openItemKey = null,
                isChannelMuted = { it == "c-muted" },
            )

        // Pinned DM received its attachment instead of creating a duplicate ArtifactHome row.
        val pinAtt = assertNotNull(result.pinnedAttachments[pinnedDm.key])
        assertEquals(listOf("pt_pin_dm"), pinAtt.artifacts.map { it.activityObject?.objectId })
        assertEquals("2026-07-01T10:25:00.000Z", pinAtt.sortAt)

        // Channel c1: linked-read + unread visible (oldest -> newest); collapsed-read hidden from visible,
        // yet retained in allArtifacts so sortAt stays 10:30 (reading never moves or re-dates the row).
        val convEntry = assertIs<ActivityGroupedEntry.Conversation>(result.entries.first())
        assertEquals("channel:c1", convEntry.key)
        assertEquals(listOf("pt_linked", "pt_unread"), convEntry.artifacts.map { it.activityObject?.objectId })
        assertEquals(listOf("pt_linked", "pt_unread", "pt_collapsed"), convEntry.allArtifacts.map { it.activityObject?.objectId })
        assertEquals("2026-07-01T10:30:00.000Z", convEntry.sortAt)
        assertEquals(2, convEntry.combinedUnreadCount())

        // Opening the collapsed Artifact beside the list keeps it visible while open.
        assertTrue(shouldShowAttachedArtifact(ch, artCollapsedRead, openItemKey = artCollapsedRead.key))
        assertFalse(shouldShowAttachedArtifact(ch, artCollapsedRead, openItemKey = null))

        // Done DM produces header-only ArtifactHome and keeps read Artifact visible until Done/new message.
        val homeEntry = result.entries.filterIsInstance<ActivityGroupedEntry.ArtifactHome>().single()
        assertEquals("dm-done", homeEntry.home.channelId)
        assertEquals(listOf("pt_done_dm"), homeEntry.artifacts.map { it.activityObject?.objectId })

        // Followed thread attached its Artifact; missing thread & muted channel stayed standalone.
        val threadEntry =
            result.entries.filterIsInstance<ActivityGroupedEntry.Conversation>().first { it.key == "thread:t1" }
        assertEquals(listOf("pt_thread"), threadEntry.artifacts.map { it.activityObject?.objectId })
        val standaloneIds =
            result.entries
                .filterIsInstance<ActivityGroupedEntry.StandaloneObject>()
                .mapNotNull { it.item.activityObject?.objectId }
                .toSet()
        assertEquals(setOf("pt_orphan_thread", "pt_muted"), standaloneIds)
    }

    @Test
    fun replyAndArtifactBudgetAndGuideContinuityMatchKirbyRules() {
        assertEquals(ActivityReplyArtifactBudget(maxReplies = 2, hideReplyMoreLine = false), activityReplyAndArtifactBudget(3, 0))
        // Kirby #7: 2 replies + 1 Artifact shows both replies + 1 Artifact (no "1 earlier reply").
        assertEquals(ActivityReplyArtifactBudget(maxReplies = 2, hideReplyMoreLine = false), activityReplyAndArtifactBudget(2, 1))
        assertEquals(ActivityReplyArtifactBudget(maxReplies = 2, hideReplyMoreLine = false), activityReplyAndArtifactBudget(1, 1))
        assertEquals(ActivityReplyArtifactBudget(maxReplies = 1, hideReplyMoreLine = false), activityReplyAndArtifactBudget(3, 1))
        assertEquals(ActivityReplyArtifactBudget(maxReplies = 1, hideReplyMoreLine = true), activityReplyAndArtifactBudget(3, 2))

        // Tree guide vertical pass on "N more / Hide" never splits or dangles across mixed rows.
        assertTrue(activityArtifactMorePassesGuide(hiddenCount = 1, expanded = false, newestGuided = true, olderAllGuided = false))
        assertFalse(activityArtifactMorePassesGuide(hiddenCount = 1, expanded = false, newestGuided = false, olderAllGuided = true))
        assertFalse(activityArtifactMorePassesGuide(hiddenCount = 1, expanded = true, newestGuided = true, olderAllGuided = false))
        assertTrue(activityArtifactMorePassesGuide(hiddenCount = 1, expanded = true, newestGuided = true, olderAllGuided = true))
    }

    @Test
    fun allocateArtifactCommentLineWidthsMatchesKirby1751Rule() {
        // Both fit: intrinsic widths, zero gap after short title.
        assertEquals(
            ArtifactCommentLineWidths(titleMaxPx = 80, commentMaxPx = 90),
            allocateArtifactCommentLineWidths(availablePx = 300, titleIntrinsicPx = 80, commentIntrinsicPx = 90, titleMinBudgetPx = 120),
        )
        // Long title + short comment: comment keeps full width, title fills rest.
        assertEquals(
            ArtifactCommentLineWidths(titleMaxPx = 220, commentMaxPx = 80),
            allocateArtifactCommentLineWidths(availablePx = 300, titleIntrinsicPx = 400, commentIntrinsicPx = 80, titleMinBudgetPx = 120),
        )
        // Short title + long comment: title keeps intrinsic width, comment fills rest.
        assertEquals(
            ArtifactCommentLineWidths(titleMaxPx = 60, commentMaxPx = 240),
            allocateArtifactCommentLineWidths(availablePx = 300, titleIntrinsicPx = 60, commentIntrinsicPx = 400, titleMinBudgetPx = 120),
        )
        // Both long: title yields to min(16ch, 50%), comment gets remaining width.
        assertEquals(
            ArtifactCommentLineWidths(titleMaxPx = 120, commentMaxPx = 180),
            allocateArtifactCommentLineWidths(availablePx = 300, titleIntrinsicPx = 400, commentIntrinsicPx = 400, titleMinBudgetPx = 120),
        )
        // Narrow container where 50% < 16ch: title yields to 50%.
        assertEquals(
            ArtifactCommentLineWidths(titleMaxPx = 100, commentMaxPx = 100),
            allocateArtifactCommentLineWidths(availablePx = 200, titleIntrinsicPx = 400, commentIntrinsicPx = 400, titleMinBudgetPx = 140),
        )
    }

    @Test
    fun actorOmissionAndSwipeDoneCancelAndMenuRulesHold() {
        assertTrue(artifactTierShouldOmitActorName("u-1", "Milo", ArtifactTierParentSender("u-1", "Milo")))
        assertFalse(artifactTierShouldOmitActorName("u-2", "Milo", ArtifactTierParentSender("u-1", "Milo")))
        assertTrue(artifactTierShouldOmitActorName(null, "Milo", ArtifactTierParentSender(null, "milo")))
        assertFalse(artifactTierShouldOmitActorName("u-1", "Milo", null))

        // Kirby #6: Done cancel when companion doneFrontierSeq changes or new unread Artifact arrives;
        // independently pinned Artifacts on All are ignored.
        val dm = dmRow("dm-1", unreadCount = 0)
        val existingArt = artifactRow("pt_1", homeKind = "dm", homeChannelId = "dm-1", doneFrontierSeq = "10", unreadCount = 0)
        val pending =
            ActivityPendingSwipeDone(
                item = dm,
                action = ActivitySwipeDeferredAction.Done,
                token = 1L,
                companionArtifacts = listOf(existingArt),
            )
        assertFalse(activitySwipeDoneHasNewArtifactNews(pending, listOf(existingArt), pinnedKeys = emptySet(), onAll = true))

        val advancedArt = artifactRow("pt_1", homeKind = "dm", homeChannelId = "dm-1", doneFrontierSeq = "11", unreadCount = 1)
        assertTrue(activitySwipeDoneHasNewArtifactNews(pending, listOf(advancedArt), pinnedKeys = emptySet(), onAll = true))

        val newPinnedArt = artifactRow("pt_2", homeKind = "dm", homeChannelId = "dm-1", doneFrontierSeq = "1", unreadCount = 1)
        assertFalse(activitySwipeDoneHasNewArtifactNews(pending, listOf(newPinnedArt), pinnedKeys = setOf(newPinnedArt.key), onAll = true))
        assertTrue(activitySwipeDoneHasNewArtifactNews(pending, listOf(newPinnedArt), pinnedKeys = setOf(newPinnedArt.key), onAll = false))

        // Flag OFF, muted channel, and unfollowed thread never cancel Done for standalone unread Artifacts.
        val standaloneUnread = artifactRow("pt_standalone", homeKind = "dm", homeChannelId = "dm-1", doneFrontierSeq = "5", unreadCount = 1)
        val pendingNoCompanions = ActivityPendingSwipeDone(item = dm, action = ActivitySwipeDeferredAction.Done, token = 2L)
        assertFalse(
            activitySwipeDoneHasNewArtifactNews(
                pending = pendingNoCompanions,
                storeItems = listOf(standaloneUnread),
                pinnedKeys = emptySet(),
                onAll = true,
                enabled = false,
            ),
        )
        assertFalse(
            activitySwipeDoneHasNewArtifactNews(
                pending = pendingNoCompanions,
                storeItems = listOf(standaloneUnread),
                pinnedKeys = emptySet(),
                onAll = true,
                enabled = true,
                mutedChannelIds = setOf("dm-1"),
            ),
        )
        val unfollowedThread = threadRow("t-unfollowed", parentChannelId = "c1", isFollowing = false)
        val unfollowedThreadArt = artifactRow("pt_t", homeKind = "channel", homeChannelId = "c1", homeThreadChannelId = "t-unfollowed", unreadCount = 1)
        assertFalse(
            activitySwipeDoneHasNewArtifactNews(
                pending = ActivityPendingSwipeDone(item = unfollowedThread, action = ActivitySwipeDeferredAction.Done, token = 3L),
                storeItems = listOf(unfollowedThreadArt),
                pinnedKeys = emptySet(),
                onAll = true,
                enabled = true,
            ),
        )
        // Pre-existing Artifact snapshotted in knownArtifactFrontiers does not cancel Done unless its frontier changes.
        val pendingWithSnapshot =
            pendingNoCompanions.copy(
                knownArtifactFrontiers = activityKnownArtifactFrontiersForParent(dm, listOf(standaloneUnread)),
            )
        assertFalse(activitySwipeDoneHasNewArtifactNews(pendingWithSnapshot, listOf(standaloneUnread), pinnedKeys = emptySet(), onAll = true))

        // Pinned conversation Done exit preserves captured companion Artifacts across the exit animation.
        val exitState =
            ActivityRowExitState().start(
                item = dm,
                actionId = "done",
                companionArtifacts = listOf(existingArt),
            )
        assertEquals(setOf(existingArt.key), exitState.exitingCompanionKeys())
        val (_, completedExit) = exitState.complete(dm.key)
        assertEquals(listOf(existingArt), completedExit?.companionArtifacts)

        // Synthetic ArtifactHome item keeps unreadCount = 0 / hasMention = false; header menu toggle-read follows companions.
        val homeMeta = ActivityArtifactHomeMetadata(kind = "dm", channelId = "dm-1", label = "@Milo", peerDisplayName = "Milo", loungeAgent = null)
        val synthetic = homeMeta.toSyntheticConversationItem("2026-07-01T10:05:00.000Z")
        assertEquals(0, synthetic.unreadCount)
        assertFalse(synthetic.hasMention)
        val homeEntry = ActivityGroupedEntry.ArtifactHome(key = "artifact-home:dm:dm-1", home = homeMeta, artifacts = listOf(newPinnedArt), sortAt = "2026-07-01T10:05:00.000Z")
        assertEquals(
            "dm:dm-1",
            activityExternalSelectedItemKey(
                items = emptyList(),
                externalSelectedThreadId = "dm-1",
                externalSelectedArtifactId = null,
                artifactHomeEntries = listOf(homeEntry),
            ),
        )

        // Child Artifact menu omits Done; ArtifactHome menu offers Mark as read only when unread (never Mark as unread).
        val childMenu = activityContextMenuActionIds(existingArt, hideDone = true)
        assertFalse("done" in childMenu)

        val readHomeMenu = activityContextMenuActionIds(synthetic, mutedByChannelId = mapOf("dm-1" to false), activityPinsEnabled = true, headerOnlyArtifactHome = true, hasUnreadAttachedArtifacts = false)
        assertFalse("toggle-read" in readHomeMenu)
        assertTrue("done" in readHomeMenu)
        assertTrue("pin-activity" in readHomeMenu)
        assertTrue("mute-activity" in readHomeMenu)

        val unreadHomeMenu = activityContextMenuActionIds(synthetic, headerOnlyArtifactHome = true, hasUnreadAttachedArtifacts = true)
        assertTrue("toggle-read" in unreadHomeMenu)

        // Read conversation with unread attached Artifact swipes right to Read.
        assertEquals(ActivitySwipeButton.Unread, dm.activitySwipeStartButton(hasUnreadAttachedArtifacts = false))
        assertEquals(ActivitySwipeButton.Read, dm.activitySwipeStartButton(hasUnreadAttachedArtifacts = true))

        // Group object undo restores all grouped Artifacts.
        val undone = mutableListOf<String>()
        val undoState = ActivityObjectUndoState().doneGroup(listOf(existingArt, newPinnedArt))
        undoState.undo(undoState.pending!!.token) { undone += it.key }
        assertEquals(listOf(existingArt.key, newPinnedArt.key), undone)
    }

    @Test
    fun crossDayCalendarCheckDetectsDifferentLocalDay() {
        val utc = RaftTimeContext(localOffsetMinutes = 0, nowEpochMillis = parseRaftTimestampEpochMillisOrNull("2026-07-02T12:00:00.000Z")!!)
        assertTrue(isSameActivityCalendarDay("2026-07-01T01:00:00.000Z", "2026-07-01T23:59:00.000Z", utc))
        assertFalse(isSameActivityCalendarDay("2026-06-30T23:59:00.000Z", "2026-07-01T00:01:00.000Z", utc))

        val shanghai = RaftTimeContext(localOffsetMinutes = 480, nowEpochMillis = utc.nowEpochMillis)
        // 2026-06-30 16:30Z is 2026-07-01 00:30+08:00 (same local day as 2026-07-01 02:00Z = 10:00+08:00).
        assertTrue(isSameActivityCalendarDay("2026-06-30T16:30:00.000Z", "2026-07-01T02:00:00.000Z", shanghai))
    }
}
