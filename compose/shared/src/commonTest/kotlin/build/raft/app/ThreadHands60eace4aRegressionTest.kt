package build.raft.app

import build.raft.app.data.InboxItem
import build.raft.app.data.InboxTaskConversation
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.TaskId
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.RetractedAtUnknown
import build.raft.app.thread.ThreadActivityOpenSeedSource
import build.raft.app.thread.canUseFocusedLatestSilentCalibration
import build.raft.app.thread.preserveStableTimelineFrom
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.thread.threadActivityOpenSeedMessages
import build.raft.app.thread.threadActivityOpenSeedTaskTitle
import build.raft.app.thread.threadHeaderFallbackDisplayModel
import build.raft.app.thread.threadMessageShowsSeedRefreshLoadingIndicator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Regressions for Hands 60eace4a (dm:@artin:#187):
 * 1. Untruncated Activity preview stand-ins (e.g. an action card's fallback text) must show a
 *    loading indicator while the canonical refresh is still in flight.
 * 2. Task conversations opened from Activity must seed and preserve their `#channel:#N title`
 *    instead of flashing generic "Channel" ("频道") while `GET /api/tasks/channel/:id` loads.
 * 3. A lone 1-message loose anchor or preview-only Activity seed focused on the latest message
 *    must never trigger silent first-frame calibration that hides the older-messages loader.
 */
class ThreadHands60eace4aRegressionTest {
    @Test
    fun unhydratedActivitySeedShowsRefreshLoadingIndicatorOnlyWhileRefreshing() {
        val seedActionCardPreview =
            RaftThreadMessageItem(
                id = "977c1f8f",
                authorId = "agent-lagoon",
                authorName = "Lagoon",
                authorKind = "agent",
                body = "Prepared a feedback draft for you",
                timestampLabel = "2026-12-05T15:15:00Z",
                activityPreviewSeed = true,
                activityPreviewTruncated = false,
            )

        assertTrue(
            threadMessageShowsSeedRefreshLoadingIndicator(
                message = seedActionCardPreview,
                activityPreviewRefreshing = true,
            ),
            "untruncated Activity seed must show loading indicator while canonical refresh is in flight",
        )
        assertFalse(
            threadMessageShowsSeedRefreshLoadingIndicator(
                message = seedActionCardPreview,
                activityPreviewRefreshing = false,
            ),
            "indicator disappears once refresh completes or fails offline",
        )
        assertFalse(
            threadMessageShowsSeedRefreshLoadingIndicator(
                message = seedActionCardPreview.copy(activityPreviewSeed = false),
                activityPreviewRefreshing = true,
            ),
            "canonical message never shows Activity seed spinner",
        )
        assertFalse(
            threadMessageShowsSeedRefreshLoadingIndicator(
                message = seedActionCardPreview.copy(activityPreviewTruncated = true),
                activityPreviewRefreshing = true,
            ),
            "truncated preview keeps its dedicated immediate indicator path",
        )
        assertFalse(
            threadMessageShowsSeedRefreshLoadingIndicator(
                message = seedActionCardPreview.copy(deletedAt = RetractedAtUnknown),
                activityPreviewRefreshing = true,
            ),
            "retracted seed never shows a spinner",
        )
        assertFalse(
            threadMessageShowsSeedRefreshLoadingIndicator(
                message = seedActionCardPreview.copy(hiddenForMe = true),
                activityPreviewRefreshing = true,
            ),
            "hidden-for-me seed never shows a spinner",
        )
    }

    @Test
    fun taskConversationActivityRowSeedsTitleAndMessagesInsteadOfChannelFallback() {
        val taskRow =
            InboxItem(
                key = "task-50a5580f",
                kind = InboxItemKind.Thread,
                channelId = ChannelId("parent-72d43bf4"),
                channelName = "proj-mobile",
                threadChannelId = ChannelId("50a5580f"),
                parentChannelId = ChannelId("parent-72d43bf4"),
                parentChannelName = "proj-mobile",
                parentMessagePreview = "#proj-mobile:#554 Release 1.35.2 train",
                latestActivityMessageId = MessageId("msg-latest"),
                latestActivityPreview = "Play production build uploaded",
                latestActivityAt = "2026-12-05T15:12:00Z",
                latestActivitySenderId = "agent-lagoon",
                latestActivitySenderName = "Lagoon",
                latestActivitySenderKind = MemberKind.Agent,
                taskNumber = 554,
                taskConversation = InboxTaskConversation(taskId = TaskId("dc42fd93"), taskTitle = "Release 1.35.2 train"),
            )
        val taskRoute =
            RaftThreadScreenPayload(
                instanceId = "shared-shell-thread-50a5580f",
                title = "Channel",
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = RaftTaskConversationChannelKind,
                sourceThreadId = "50a5580f",
                streamChannelId = "50a5580f",
            )
        val source =
            ThreadActivityOpenSeedSource(
                ownerServerId = "server-1",
                ownerUserId = "u-artin",
                items = listOf(taskRow),
            )
        val routeIdentity = taskRoute.resolveThreadRouteIdentity()

        val seededTitle =
            threadActivityOpenSeedTaskTitle(
                source = source,
                routeIdentity = routeIdentity,
                serverId = "server-1",
                principalId = "u-artin",
            )
        assertEquals("#proj-mobile:#554 Release 1.35.2 train", seededTitle)
        assertNull(
            threadActivityOpenSeedTaskTitle(
                source = source,
                routeIdentity = routeIdentity,
                serverId = "server-other",
                principalId = "u-artin",
            ),
            "cross-server Activity row must never seed title",
        )

        val seededMessages =
            threadActivityOpenSeedMessages(
                source = source,
                routeIdentity = routeIdentity,
                serverId = "server-1",
                principalId = "u-artin",
            )
        assertEquals(listOf("msg-latest"), seededMessages.map { it.id })

        val loadingHeader = taskRoute.copy(title = requireNotNull(seededTitle)).threadHeaderFallbackDisplayModel()
        assertEquals(
            "#proj-mobile:#554 Release 1.35.2 train",
            loadingHeader.title,
            "task conversation must display its seeded title even while messages are still loading",
        )
    }

    @Test
    fun preserveStableTimelineFromKeepsKnownTaskTitleWhenRefreshReturnsTaskPendingFallback() {
        val previous =
            RaftThreadScreenPayload(
                instanceId = "shared-shell-thread-50a5580f",
                title = "#proj-mobile:#554 Release 1.35.2 train",
                status = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = RaftTaskConversationChannelKind,
                sourceThreadId = "50a5580f",
                streamChannelId = "50a5580f",
            )
        val refreshedPendingBlank = previous.copy(title = "")
        val refreshedPendingGeneric = previous.copy(title = "Channel")
        val refreshedRenamed = previous.copy(title = "#proj-mobile:#554 Release 1.35.2 shipped")

        assertEquals(
            "#proj-mobile:#554 Release 1.35.2 train",
            refreshedPendingBlank.preserveStableTimelineFrom(previous).title,
        )
        assertEquals(
            "#proj-mobile:#554 Release 1.35.2 train",
            refreshedPendingGeneric.preserveStableTimelineFrom(previous).title,
        )
        assertEquals(
            "#proj-mobile:#554 Release 1.35.2 shipped",
            refreshedRenamed.preserveStableTimelineFrom(previous).title,
        )
    }

    @Test
    fun focusedLatestSilentCalibrationNeverSilencesSingleMessageStandInOrPreviewOnlySeed() {
        val previewOnly =
            listOf(
                RaftThreadMessageItem(
                    id = "m-anchor",
                    authorId = "u1",
                    authorName = "Artin",
                    body = "Prepared a feedback draft for you",
                    timestampLabel = "2026-12-05T15:15:00Z",
                    activityPreviewSeed = true,
                )
            )
        val canonicalSingle = listOf(previewOnly.single().copy(activityPreviewSeed = false, seq = 200))
        val canonicalTwo =
            listOf(
                canonicalSingle.single().copy(id = "m-prev", seq = 199),
                canonicalSingle.single(),
            )

        assertFalse(
            canUseFocusedLatestSilentCalibration(
                messages = previewOnly,
                focusedMessageId = "m-anchor",
                durableReachedOldest = false,
                effectiveKnownReplyCount = null,
            ),
            "preview-only stand-in must not silence loading indicators",
        )
        assertFalse(
            canUseFocusedLatestSilentCalibration(
                messages = canonicalSingle,
                focusedMessageId = "m-anchor",
                durableReachedOldest = false,
                effectiveKnownReplyCount = null,
            ),
            "lone 1-message loose anchor without proven oldest boundary must not silence loading indicators",
        )
        assertFalse(
            canUseFocusedLatestSilentCalibration(
                messages = canonicalTwo,
                focusedMessageId = "m-anchor",
                durableReachedOldest = false,
                effectiveKnownReplyCount = 12,
            ),
            "partial local window smaller than knownReplyCount must not silence older loading",
        )
        assertTrue(
            canUseFocusedLatestSilentCalibration(
                messages = canonicalSingle,
                focusedMessageId = "m-anchor",
                durableReachedOldest = true,
                effectiveKnownReplyCount = null,
            ),
            "proven single-message conversation reaching oldest may calibrate silently",
        )
        assertTrue(
            canUseFocusedLatestSilentCalibration(
                messages = canonicalTwo,
                focusedMessageId = "m-anchor",
                durableReachedOldest = false,
                effectiveKnownReplyCount = 2,
            ),
            "canonical replies covering knownReplyCount may calibrate silently",
        )
    }
}
