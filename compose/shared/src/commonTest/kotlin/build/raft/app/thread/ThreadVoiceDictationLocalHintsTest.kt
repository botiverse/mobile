package build.raft.app.thread

import build.raft.app.data.collectVoiceDictationRecentTextFromSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * `#wg-mobile-sync:#548` / `#wg-live:#83` (`slock#19250`):
 * Pure adapter tests for [buildLocalVoiceDictationRecentTextSnapshot] mapping loaded
 * [RaftThreadMessageItem]s into `start.context.text`.
 */
class ThreadVoiceDictationLocalHintsTest {
    private fun msg(
        id: String,
        body: String,
        authorName: String = "Alice",
        authorHandle: String = "alice",
        deletedAt: String? = null,
        hiddenForMe: Boolean = false,
        messageType: String = "Chat",
        deliveryState: String = ThreadMessageDeliverySent,
        voiceCallId: String? = null,
    ): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = id,
            authorId = "u-$id",
            authorName = authorName,
            authorHandle = authorHandle,
            body = body,
            deletedAt = deletedAt,
            hiddenForMe = hiddenForMe,
            messageType = messageType,
            deliveryState = deliveryState,
            voiceCallId = voiceCallId,
        )

    @Test
    fun includesOriginMessageOnShortReplyThreadAndFiltersExcludedItems() {
        val origin = msg(id = "m-origin", body = "今天发布 1.41.0 吗", authorName = "Artin")
        val replies =
            listOf(
                msg(id = "m-sys", body = "System notice", messageType = "System"),
                msg(id = "m-del", body = "deleted", deletedAt = "2026-12-16T00:00:00Z"),
                msg(id = "m-hidden", body = "hidden", hiddenForMe = true),
                msg(id = "m-fail", body = "failed send", deliveryState = ThreadMessageDeliveryFailed),
                msg(id = "m-call", body = "call record", voiceCallId = "call-1"),
                msg(id = "m-reply", body = "是的，正在收尾", authorName = "Lagoon"),
            )
        val snapshot =
            assertNotNull(
                buildLocalVoiceDictationRecentTextSnapshot(
                    serverId = "srv-1",
                    currentServerId = "srv-1",
                    channelId = "ch-1",
                    timelineMessages = replies,
                    originMessage = origin,
                    knownChannelServerId = "srv-1",
                ),
            )
        val collected = collectVoiceDictationRecentTextFromSnapshot(snapshot)
        assertEquals("Artin: 今天发布 1.41.0 吗\nLagoon: 是的，正在收尾", collected)
    }

    @Test
    fun failsClosedWhenServerOrKnownChannelServerMismatches() {
        val item = msg(id = "m-1", body = "hello")
        assertNull(
            buildLocalVoiceDictationRecentTextSnapshot(
                serverId = "srv-1",
                currentServerId = "srv-2",
                channelId = "ch-1",
                timelineMessages = listOf(item),
            ),
        )
        val mismatchKnown =
            assertNotNull(
                buildLocalVoiceDictationRecentTextSnapshot(
                    serverId = "srv-1",
                    currentServerId = "srv-1",
                    channelId = "ch-1",
                    timelineMessages = listOf(item),
                    knownChannelServerId = "srv-2",
                ),
            )
        assertNull(collectVoiceDictationRecentTextFromSnapshot(mismatchKnown))
    }
}
