@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.data.DelegatedReceipt
import build.raft.app.data.DelegatedReceiptLine
import build.raft.app.data.DelegatedReceiptRetractablePendingKey
import build.raft.app.data.MessageUiSnapshotOmittedKey
import build.raft.app.data.ResolvedMessageUi
import build.raft.app.data.WireActionCardMetadataSerializer
import build.raft.app.data.delegatedReceiptOf
import build.raft.app.data.isDelegatedReceiptRetractablePending
import build.raft.app.data.isMessageUiSnapshotOmitted
import build.raft.app.data.messageUiMetadata
import build.raft.app.data.resolveMessageUiFromMetadata
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.network.sync.UnifiedScopeProjection
import build.raft.app.network.sync.toThreadMessageItem
import build.raft.messagesync.core.ScopeCoverageSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class ThreadMessageActionMetadataHostTest {
    private val wireJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val sourceHash = "a".repeat(64)
    private val fullMessageUiJson =
        """{"kind":"message-ui","version":1,"source":"export default function V(){return <div>hi</div>;}","sourceHash":"$sourceHash","registryVersion":"raft-message-ui@1","snapshot":{"protocolVersion":2,"stateSeq":0,"root":{"id":"n0:r","tag":"div","children":["hi"]}}}"""
    private val omittedMessageUiJson =
        """{"kind":"message-ui","version":1,"source":"export default function V(){return <div>hi</div>;}","sourceHash":"$sourceHash","registryVersion":"raft-message-ui@1"}"""

    @Test
    fun messageUiOmittedSnapshotFetchesOnceOnDisplayAndRetriesAfterOfflineError() = runTest {
        var calls = 0
        var online = false
        val fullWire = wireJson.decodeFromString(WireActionCardMetadataSerializer, fullMessageUiJson)
        val host = ThreadMessageActionMetadataHost { _ ->
            calls += 1
            if (!online) false to null else true to fullWire
        }

        // Offline: returns reached=false and does not poison cache.
        val (offlineReached, offlineMeta) = host.fetchMessageUiMetadata("msg-ui-1", sourceHash)
        assertFalse(offlineReached)
        assertTrue(offlineMeta.isEmpty())
        assertNull(host.peekMessageUiMetadata("msg-ui-1", sourceHash))
        assertEquals(1, calls)

        // Back online: fetches once, caches, and resolves Ready.
        online = true
        val (onlineReached, onlineMeta) = host.fetchMessageUiMetadata("msg-ui-1", sourceHash)
        assertTrue(onlineReached)
        assertIs<ResolvedMessageUi.Ready>(resolveMessageUiFromMetadata(onlineMeta))
        assertEquals(onlineMeta, host.peekMessageUiMetadata("msg-ui-1", sourceHash))
        assertEquals(2, calls)

        // Subsequent display hits cache with zero extra network calls.
        val (cachedReached, cachedMeta) = host.fetchMessageUiMetadata("msg-ui-1", sourceHash)
        assertTrue(cachedReached)
        assertEquals(onlineMeta, cachedMeta)
        assertEquals(2, calls)
    }

    @Test
    fun delegatedReceiptRefreshesViewerRetractableOnlineDeduplicatesAndRefetchesAfterEviction() = runTest {
        var calls = 0
        var online = false
        val host = ThreadMessageActionMetadataHost { id ->
            calls += 1
            if (!online) {
                false to null
            } else {
                true to wireJson.decodeFromString(
                    WireActionCardMetadataSerializer,
                    """{"kind":"delegated-receipt","delegatedReceipt":{"messageId":"d-$id","channelId":"ch-1","deletedAt":null,"retractable":true,"conversationRef":"#general","conversationType":"channel","preview":"On it"}}""",
                )
            }
        }

        // Offline: returns null, does not mark permanently fetched.
        assertNull(host.ensureDelegatedReceipt("msg-rcpt-0"))
        assertNull(host.delegatedReceipts.value["msg-rcpt-0"])
        assertEquals(1, calls)

        // Online: populates viewer-scoped retractable=true and caches.
        online = true
        val refreshed = assertNotNull(host.ensureDelegatedReceipt("msg-rcpt-0"))
        assertTrue(refreshed.lines.single().retractable)
        assertEquals(refreshed, host.delegatedReceipts.value["msg-rcpt-0"])
        assertEquals(2, calls)

        // Repeated call does not hit network again.
        assertEquals(refreshed, host.ensureDelegatedReceipt("msg-rcpt-0"))
        assertEquals(2, calls)

        // Eviction (>64 receipts) removes oldest entry cleanly so re-scrolling refetches instead of deadlocking at null.
        for (i in 1..65) {
            assertNotNull(host.ensureDelegatedReceipt("msg-rcpt-$i"))
        }
        assertNull(host.delegatedReceipts.value["msg-rcpt-0"])
        val callsBeforeRefetch = calls
        val refetched = assertNotNull(host.ensureDelegatedReceipt("msg-rcpt-0"))
        assertTrue(refetched.lines.single().retractable)
        assertEquals(callsBeforeRefetch + 1, calls)
    }

    @Test
    fun multiLineDelegatedReceiptRefreshNeverShadowsV2Retraction() {
        val cached = DelegatedReceipt(
            lines = listOf(
                DelegatedReceiptLine("d-1", "ch-1", deletedAt = null, retractable = true, "#ops", "channel", null, null, "First"),
                DelegatedReceiptLine("d-2", "ch-2", deletedAt = null, retractable = true, "#eng", "channel", null, null, "Second"),
            ),
        )
        // V2 now reports d-1 retracted (`deletedAt != null`), while d-2 is still pending retractable refresh.
        val freshFromV2 = DelegatedReceipt(
            lines = listOf(
                DelegatedReceiptLine("d-1", "ch-1", deletedAt = "2026-12-16T05:00:00.000Z", retractable = false, "#ops", "channel", null, null, "First"),
                DelegatedReceiptLine("d-2", "ch-2", deletedAt = null, retractable = false, "#eng", "channel", null, null, "Second"),
            ),
        )
        val merged = mergeRefreshedDelegatedReceiptRetractable(current = freshFromV2, refreshed = cached)
        assertEquals("2026-12-16T05:00:00.000Z", merged.lines[0].deletedAt)
        assertFalse(merged.lines[0].retractable, "retracted line must stay non-retractable even if cached refresh had retractable=true")
        assertNull(merged.lines[1].deletedAt)
        assertTrue(merged.lines[1].retractable, "live line adopts cached retractable=true")
    }

    @Test
    fun replyThreadOriginMessageFetchUsesParentChannelIdWhileRepliesUseThreadChannelId() {
        assertEquals(
            "ch-parent",
            resolveMessageActionMetadataFetchChannelId(
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                defaultChannelId = "th-reply",
                parentChannelId = "ch-parent",
                originMessageId = "msg-origin",
                messageId = "msg-origin",
            ),
        )
        assertEquals(
            "th-reply",
            resolveMessageActionMetadataFetchChannelId(
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                defaultChannelId = "th-reply",
                parentChannelId = "ch-parent",
                originMessageId = "msg-origin",
                messageId = "msg-reply-1",
            ),
        )
        assertEquals(
            "ch-main",
            resolveMessageActionMetadataFetchChannelId(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                defaultChannelId = "ch-main",
                parentChannelId = null,
                originMessageId = null,
                messageId = "msg-1",
            ),
        )
    }

    @Test
    fun reactiveV2ProjectionPreservesLiveSnapshotRetractableAndMessageCardRevisionBody() {
        val partition = DurablePartitionKey("server-a", "user-1", SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID, "env-test")
        val scope = SyncScopeKey(partition, "channel-a", "channel")
        val coverage = ScopeCoverageSummary(
            reachesOldest = true,
            headAtVerify = true,
            highestCoveredSeq = 3L,
            lowestCoveredSeq = 1L,
            hasOlderGap = false,
            hasNewerGap = false,
            segmentCount = 1,
            hasLocalCoverage = true,
        )

        // 1. Live full message-ui snapshot on screen is NOT wiped by a reactive V2 row with snapshot omitted (>64 KiB).
        val liveUiMetadata =
            wireJson.decodeFromString(WireActionCardMetadataSerializer, fullMessageUiJson).messageUiMetadata()
        val liveUiRow = RaftThreadMessageItem(
            id = "m-ui",
            authorId = "agent-1",
            authorName = "Reef",
            authorKind = "agent",
            isOwn = false,
            avatarLabel = "R",
            timestampLabel = "2026-12-16T04:00:00.000Z",
            seq = 1L,
            messageType = "Chat",
            metadata = liveUiMetadata,
            body = "Metrics",
            replyCount = 0,
        )
        val omittedUiEnvelope = envelope(
            id = "m-ui",
            seq = 1L,
            messageType = "chat",
            content = "Metrics",
            replyCount = 1,
            actionMetadata = Json.parseToJsonElement(omittedMessageUiJson).jsonObject,
        )
        assertTrue(isMessageUiSnapshotOmitted(assertNotNull(omittedUiEnvelope.toThreadMessageItem("user-1")).metadata))

        // 2. Live delegated-receipt with retractable=true is preserved on reactive V2 update whose retractable was stripped,
        //    and flips retractable=false once V2 marks the delegated message deletedAt != null.
        val liveReceiptMeta = mapOf(
            "delegatedReceipt.json" to
                """{"kind":"delegated-receipt","delegatedReceipt":{"messageId":"d-1","channelId":"ch-1","deletedAt":null,"retractable":true,"conversationRef":"#general","conversationType":"channel","preview":"Hi"}}""",
        )
        val liveReceiptRow = RaftThreadMessageItem(
            id = "m-rcpt",
            authorId = "system",
            authorName = "System",
            authorKind = "system",
            isOwn = false,
            avatarLabel = "S",
            timestampLabel = "2026-12-16T04:00:01.000Z",
            seq = 2L,
            messageType = "System",
            metadata = liveReceiptMeta,
            body = "Sent for you",
            replyCount = 0,
        )
        val strippedReceiptEnvelope = envelope(
            id = "m-rcpt",
            seq = 2L,
            messageType = "system",
            content = "Sent for you",
            replyCount = 1,
            actionMetadata = Json.parseToJsonElement(
                """{"kind":"delegated-receipt","delegatedReceipt":{"messageId":"d-1","channelId":"ch-1","deletedAt":null,"conversationRef":"#general","conversationType":"channel","preview":"Hi"}}""",
            ).jsonObject,
        )
        assertTrue(isDelegatedReceiptRetractablePending(assertNotNull(strippedReceiptEnvelope.toThreadMessageItem("user-1")).metadata))

        // 3. Older message-card revision (rev 1 over rev 2) preserves BOTH newer metadata AND newer body text.
        val liveCardMeta = mapOf(
            "messageCard.card" to """{"version":1,"root":"r","elements":{"r":{"type":"Text","props":{"text":"Rev 2"}}}}""",
            "messageCard.revision" to "2",
        )
        val liveCardRow = RaftThreadMessageItem(
            id = "m-card",
            authorId = "agent-1",
            authorName = "Reef",
            authorKind = "agent",
            isOwn = false,
            avatarLabel = "R",
            timestampLabel = "2026-12-16T04:00:02.000Z",
            seq = 3L,
            messageType = "Chat",
            metadata = liveCardMeta,
            body = "Rev 2 fallback body",
            replyCount = 0,
        )
        val staleCardEnvelope = envelope(
            id = "m-card",
            seq = 3L,
            messageType = "chat",
            content = "Rev 1 stale body",
            replyCount = 1,
            actionMetadata = Json.parseToJsonElement(
                """{"kind":"message-card","revision":1,"card":{"version":1,"root":"r","elements":{"r":{"type":"Text","props":{"text":"Rev 1"}}}}}""",
            ).jsonObject,
        )

        val payload = RaftThreadScreenPayload(
            streamChannelId = "channel-a",
            title = "#general",
            messages = listOf(liveUiRow, liveReceiptRow, liveCardRow),
        )
        val merged = applyUnifiedScopeProjectionToPayload(
            currentPayload = payload,
            projection = UnifiedScopeProjection(
                scope = scope,
                canonicalEnvelopes = listOf(omittedUiEnvelope, strippedReceiptEnvelope, staleCardEnvelope),
                coverageSummary = coverage,
            ),
            currentUserId = "user-1",
        )
        val mergedUi = merged.messages[0]
        assertEquals(1, mergedUi.replyCount)
        assertFalse(MessageUiSnapshotOmittedKey in mergedUi.metadata)
        assertEquals(liveUiMetadata, mergedUi.metadata)

        val mergedReceiptRow = merged.messages[1]
        assertEquals(1, mergedReceiptRow.replyCount)
        assertFalse(DelegatedReceiptRetractablePendingKey in mergedReceiptRow.metadata)
        assertTrue(assertNotNull(delegatedReceiptOf(mergedReceiptRow.metadata)).lines.single().retractable)

        val mergedCardRow = merged.messages[2]
        assertEquals(1, mergedCardRow.replyCount)
        assertEquals(liveCardMeta, mergedCardRow.metadata)
        assertEquals("Rev 2 fallback body", mergedCardRow.body, "older message-card revision must not overwrite newer body")

        // Now V2 reports delegated line retracted (`deletedAt != null`): retractable must flip to false!
        val retractedLineEnvelope = envelope(
            id = "m-rcpt",
            seq = 2L,
            messageType = "system",
            content = "Sent for you",
            replyCount = 1,
            actionMetadata = Json.parseToJsonElement(
                """{"kind":"delegated-receipt","delegatedReceipt":{"messageId":"d-1","channelId":"ch-1","deletedAt":"2026-12-16T04:05:00.000Z","conversationRef":"#general","conversationType":"channel","preview":"Hi"}}""",
            ).jsonObject,
        )
        val afterRetract = applyUnifiedScopeProjectionToPayload(
            currentPayload = merged,
            projection = UnifiedScopeProjection(
                scope = scope,
                canonicalEnvelopes = listOf(retractedLineEnvelope),
                coverageSummary = coverage,
            ),
            currentUserId = "user-1",
        ).messages[1]
        val retractedLine = assertNotNull(delegatedReceiptOf(afterRetract.metadata)).lines.single()
        assertEquals("2026-12-16T04:05:00.000Z", retractedLine.deletedAt)
        assertFalse(retractedLine.retractable)
    }

    @Test
    fun reactiveProjectionReprojectsWhenPreparedRequestResultNoteArrives() {
        val partition = DurablePartitionKey("server-a", "user-1", SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID, "env-test")
        val scope = SyncScopeKey(partition, "channel-a", "channel")
        val coverage = ScopeCoverageSummary(
            reachesOldest = true,
            headAtVerify = true,
            highestCoveredSeq = 1L,
            lowestCoveredSeq = 1L,
            hasOlderGap = false,
            hasNewerGap = false,
            segmentCount = 1,
            hasLocalCoverage = true,
        )
        val existingRow = RaftThreadMessageItem(
            id = "m-prep",
            authorId = "agent-1",
            authorName = "Bot",
            authorKind = "agent",
            isOwn = false,
            avatarLabel = "B",
            timestampLabel = "2026-12-31T04:00:00.000Z",
            seq = 1L,
            messageType = "Chat",
            metadata = mapOf(
                "actionCard.kind" to "action-card",
                "actionCard.type" to "request:prepare",
                "actionCard.state" to "expired",
                "actionCard.resultKind" to "prepared-request",
                "actionCard.resultOutcome" to "changed_since_prepared",
            ),
            body = "",
            replyCount = 0,
        )
        val incomingEnvelope = envelope(
            id = "m-prep",
            seq = 1L,
            messageType = "chat",
            content = "",
            replyCount = 0,
            actionMetadata = Json.parseToJsonElement(
                """{"kind":"action-card","state":"expired","action":{"type":"request:prepare"},"result":{"kind":"prepared-request","outcome":"changed_since_prepared","note":"agent_archived"}}""",
            ).jsonObject,
        )
        val payload = RaftThreadScreenPayload(
            streamChannelId = "channel-a",
            title = "#general",
            messages = listOf(existingRow),
        )
        val projected = applyUnifiedScopeProjectionToPayload(
            currentPayload = payload,
            projection = UnifiedScopeProjection(
                scope = scope,
                canonicalEnvelopes = listOf(incomingEnvelope),
                coverageSummary = coverage,
            ),
            currentUserId = "user-1",
        )
        val updatedCard = assertNotNull(projected.messages.single().threadActionCard())
        assertEquals("agent_archived", updatedCard.resultNote)
        assertTrue(updatedCard.isUnrunnablePreparedRequest)

        // Applying the same envelope once resultNote matches hits the reactive fast-path skip.
        val secondPass = applyUnifiedScopeProjectionToPayload(
            currentPayload = projected,
            projection = UnifiedScopeProjection(
                scope = scope,
                canonicalEnvelopes = listOf(incomingEnvelope),
                coverageSummary = coverage,
            ),
            currentUserId = "user-1",
        )
        assertTrue(secondPass === projected, "matching resultNote hits reactive fast-path skip")
    }

    private fun envelope(
        id: String,
        seq: Long,
        messageType: String,
        content: String,
        replyCount: Int,
        actionMetadata: JsonObject,
    ) = CanonicalMessageEnvelopeV2(
        fact = CanonicalMessageNodeV2(
            id = id,
            seq = seq,
            senderType = if (messageType == "system") "user" else "agent",
            senderId = if (messageType == "system") "system" else "agent-1",
            content = content,
            messageType = messageType,
            createdAt = "2026-12-16T04:00:00.000Z",
            senderName = if (messageType == "system") "System" else "Reef",
            actionMetadata = actionMetadata,
            replyCount = replyCount,
        ),
        context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-a", "channel-a")),
    )
}
