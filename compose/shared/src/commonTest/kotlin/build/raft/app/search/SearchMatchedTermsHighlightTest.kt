package build.raft.app.search

import androidx.compose.ui.text.AnnotatedString
import build.raft.app.RaftSearchHitMark
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.WireThreadLaunchPayload
import build.raft.app.data.parseSharedSearchItems
import build.raft.app.markdown.RaftMarkdownHighlightSpec
import build.raft.app.markdown.raftMarkdownHighlightRanges
import build.raft.app.markdown.withRaftMarkdownHighlightMarks
import build.raft.app.settings.homeSearchHighlightRanges
import build.raft.app.thread.toInitialPayload
import build.raft.app.thread.toThreadTimelineSlice
import build.raft.app.thread.toWireThreadLaunchPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Search `matched` alternate-form highlighting (`botiverse/slock#20169`, `#triage:#1030`):
 * - Parses optional `matched` from `GET /api/messages/search` (missing field stays empty for older servers).
 * - Highlights both query tokens and `matched` terms case-insensitively, longest-first, preserving `@`/`#` handle prefixes.
 * - Carries [RaftSearchHitMark] through [WireThreadLaunchPayload] -> [ThreadTimelineSlice] and marks opened message text.
 */
class SearchMatchedTermsHighlightTest {
    @Test
    fun parseSharedSearchItemsReadsOptionalMatchedTermsAndDefaultsEmptyForOlderServers() {
        val body =
            """
            {
              "results": [
                {
                  "id": "m-1",
                  "channelId": "ch-ops",
                  "parentChannelId": "ch-ops",
                  "parentChannelName": "ops",
                  "parentChannelType": "channel",
                  "senderId": "u-ann",
                  "senderType": "user",
                  "senderName": "ann",
                  "channelName": "ops",
                  "channelType": "channel",
                  "content": "Le Café du port",
                  "snippet": "Le Café du port",
                  "matched": ["Café", "café", "", "設定"],
                  "createdAt": "2026-12-26T01:00:00Z"
                },
                {
                  "id": "m-2",
                  "channelId": "ch-ops",
                  "parentChannelId": "ch-ops",
                  "parentChannelName": "ops",
                  "parentChannelType": "channel",
                  "senderId": "u-bob",
                  "senderType": "user",
                  "senderName": "bob",
                  "channelName": "ops",
                  "channelType": "channel",
                  "content": "plain cafe",
                  "snippet": "plain cafe",
                  "createdAt": "2026-12-26T00:59:00Z"
                }
              ],
              "hasMore": false
            }
            """.trimIndent()

        val parsed = assertNotNull(parseSharedSearchItems(body))
        assertEquals(2, parsed.items.size)
        assertEquals(listOf("Café", "設定"), parsed.items[0].searchMatchedTerms)
        assertEquals(emptyList(), parsed.items[1].searchMatchedTerms)
    }

    @Test
    fun homeSearchHighlightRangesMarksMatchedTermsBesideTypedQueryLongestFirstAndWithHandlePrefix() {
        // Mirrors web `searchEntities.test.ts` (botiverse/slock#20169).
        val text = "放弃 the Café, @Cafés and cafe"
        val ranges =
            homeSearchHighlightRanges(
                text = text,
                query = "放弃投递 cafe",
                matchedTerms = listOf("放弃", "Café", "Cafés"),
            )
        assertEquals(
            listOf("放弃", "Café", "@Cafés", "cafe"),
            ranges.map { text.substring(it.first, it.last + 1) },
        )

        // Traditional Chinese variant matched for simplified query, case-insensitive ASCII fallback.
        val zhText = "請先檢查設定頁面與 CAFÉ 項目"
        val zhRanges =
            homeSearchHighlightRanges(
                text = zhText,
                query = "设定 cafe",
                matchedTerms = listOf("設定", "Café"),
            )
        assertEquals(
            listOf("設定", "CAFÉ"),
            zhRanges.map { zhText.substring(it.first, it.last + 1) },
        )
    }

    @Test
    fun openedMessageMarkdownHighlightMarksBothQueryAndMatchedTermsWhileInThreadFindTakesPrecedence() {
        val body = "Le Café du port: CAFE and Café"
        val spec = RaftMarkdownHighlightSpec(searchQuery = "cafe", matchedTerms = listOf("Café"))
        val ranges = raftMarkdownHighlightRanges(body, findQuery = null, highlightSpec = spec)
        assertEquals(
            listOf("Café", "CAFE", "Café"),
            ranges.map { body.substring(it.first, it.last + 1) },
        )
        val styled = AnnotatedString(body).withRaftMarkdownHighlightMarks(findQuery = null, highlightSpec = spec)
        assertEquals(3, styled.spanStyles.size)

        // When inline in-thread Find is active, literal findQuery takes precedence over global searchHitMark.
        val findRanges = raftMarkdownHighlightRanges(body, findQuery = "port", highlightSpec = spec)
        assertEquals(listOf("port"), findRanges.map { body.substring(it.first, it.last + 1) })
    }

    @Test
    fun wireThreadLaunchPayloadRoundTripsSearchHitMarkIntoTimelineSlice() {
        val mark = RaftSearchHitMark(messageId = "m-1", query = "cafe", matchedTerms = listOf("Café"))
        val launch =
            WireThreadLaunchPayload(
                instanceId = "thread-ch-ops",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = RaftThreadSurfaceKind.Channel,
                sourceThreadId = "ch-ops",
                streamChannelId = "ch-ops",
                focusedMessageId = "m-1",
                focusedMessageRequestNonce = 1,
                searchHitMark = mark,
            )
        val initial = launch.toInitialPayload("fallback")
        assertEquals(mark, initial.searchHitMark)
        assertEquals(mark, initial.toThreadTimelineSlice().searchHitMark)
        assertEquals(mark, initial.toWireThreadLaunchPayload().searchHitMark)

        val withoutMark = launch.copy(searchHitMark = null).toInitialPayload("fallback")
        assertNull(withoutMark.searchHitMark)
        assertTrue(withoutMark.toThreadTimelineSlice().searchHitMark == null)
    }
}
