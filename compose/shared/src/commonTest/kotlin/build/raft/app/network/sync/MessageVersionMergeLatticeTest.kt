package build.raft.app.network.sync

import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.parseChannelThreadSummaryRecord
import build.raft.app.data.parseSharedInboxSnapshot
import build.raft.app.model.ServerId
import build.raft.messagesync.core.MessageVersionMergeDecision
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MessageVersionMergeLatticeTest {

    @Test
    fun featureFlagIsRegisteredDefaultOffRemotelyKillableAndSupportsDiagnosticOverride() = runTest {
        assertEquals("mobile_unified_message_store_v0", MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)

        val server = ServerId("s1")
        var serverEnabled = false
        val api = object : RaftFeatureFlagsApi {
            override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                HomeNetworkResponse(
                    code = 200,
                    bodyText = """{"evaluations":[{"key":"$MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY","enabled":$serverEnabled}]}""",
                )
        }
        val flags = SharedServerFeatureFlags(api)
        assertFalse(flags.isUnifiedMessageStoreEnabled(server), "unresolved must default OFF")
        flags.prefetch(server)
        assertFalse(flags.isUnifiedMessageStoreEnabled(server), "server OFF stays OFF")

        serverEnabled = true
        flags.prefetch(server, forceRefresh = true)
        assertTrue(flags.isUnifiedMessageStoreEnabled(server), "server ON enables flag")

        serverEnabled = false
        flags.prefetch(server, forceRefresh = true)
        assertFalse(flags.isUnifiedMessageStoreEnabled(server), "remote kill-switch immediately disables flag")

        var now = 1_000L
        val registry = DiagnosticFeatureFlagOverrideRegistry({ now }, ReadStateV1DiagnosticOverrideController { now })
        registry.configureEntitlement(true)
        assertTrue(MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY in registry.supportedKeys)
        val scope = DiagnosticFeatureFlagScope("https://api.example", "acct-1", "s1")
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        assertTrue(registry.decide(MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY, false, scope).finalEffective)
    }

    @Test
    fun priority1OneWayTombstoneWinsForeverEvenAgainstHigherBodyRevision() {
        val storedDeleted = MessageVersionSnapshot(
            deletedAt = "2026-12-01T10:00:00.000Z",
            bodyRevision = "2",
            content = "This message was deleted.",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        val incomingLiveHigherRev = MessageVersionSnapshot(
            deletedAt = null,
            bodyRevision = "99",
            content = "Resurrected text",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        assertEquals(
            MessageVersionMergeDecision.KeepStored,
            evaluateVersionFirstMerge(storedDeleted, incomingLiveHigherRev),
        )

        val storedLive = MessageVersionSnapshot(
            deletedAt = null,
            bodyRevision = "10",
            content = "Original",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        val incomingDeleted = MessageVersionSnapshot(
            deletedAt = "2026-12-01T10:05:00.000Z",
            bodyRevision = "11",
            content = "",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        assertEquals(
            MessageVersionMergeDecision.AcceptIncoming(needsFullHydration = false, deletePreview = true),
            evaluateVersionFirstMerge(storedLive, incomingDeleted),
        )
    }

    @Test
    fun priority2CaseANumericBigIntBodyRevisionOrderingNotLexicographical() {
        assertTrue(compareCanonicalBodyRevision("10", "9") > 0, "10 must be > 9 numerically")
        assertTrue(compareCanonicalBodyRevision("9", "10") < 0)
        assertEquals(0, compareCanonicalBodyRevision("42", "42"))
        assertTrue(
            compareCanonicalBodyRevision("100000000000000000000", "99999999999999999999") > 0,
            "must support arbitrary-precision bigints beyond Long.MAX_VALUE",
        )

        val storedRev9 = MessageVersionSnapshot(
            bodyRevision = "9",
            content = "Old body",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        val incomingRev10 = MessageVersionSnapshot(
            bodyRevision = "10",
            content = "Edited body",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        assertEquals(
            MessageVersionMergeDecision.AcceptIncoming(needsFullHydration = false, deletePreview = true),
            evaluateVersionFirstMerge(storedRev9, incomingRev10),
        )
        assertEquals(
            MessageVersionMergeDecision.KeepStored,
            evaluateVersionFirstMerge(incomingRev10, storedRev9),
        )

        // Newer preview stub (rev 10) over stored canonical (rev 9): text differs -> replace displayed & hydrate.
        val incomingPreviewRev10 = MessageVersionSnapshot(
            bodyRevision = "10",
            content = "Edited body preview",
            completeness = MessageFactCompleteness.PreviewStub,
            truncated = true,
        )
        assertEquals(
            MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate,
            evaluateVersionFirstMerge(storedRev9, incomingPreviewRev10),
        )
    }

    @Test
    fun priority2CaseB1NonBodyActionCardUpdateKeepsCanonicalFullAndMarksHydration() {
        val storedFull = MessageVersionSnapshot(
            bodyRevision = "3",
            updatedAt = "2026-12-01T10:00:00.000Z",
            content = "Please approve this deployment request\nwith full multiline details.",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        // Action card state updated -> server bumped updatedAt, but body text is unchanged!
        val nonBodyUntruncatedPreview = MessageVersionSnapshot(
            bodyRevision = null,
            updatedAt = "2026-12-01T10:01:00.000Z",
            content = "Please approve this deployment request with full multiline details.",
            completeness = MessageFactCompleteness.PreviewStub,
            truncated = false,
        )
        assertEquals(
            MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration,
            evaluateVersionFirstMerge(storedFull, nonBodyUntruncatedPreview),
        )

        // Same non-body update with truncated preview ending in ellipsis (… or ...).
        val nonBodyTruncatedEllipsis = MessageVersionSnapshot(
            bodyRevision = null,
            updatedAt = "2026-12-01T10:01:00.000Z",
            content = "Please approve this deployment…",
            completeness = MessageFactCompleteness.PreviewStub,
            truncated = true,
        )
        assertEquals(
            MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration,
            evaluateVersionFirstMerge(storedFull, nonBodyTruncatedEllipsis),
        )

        val nonBodyTruncatedThreeDots = MessageVersionSnapshot(
            bodyRevision = null,
            updatedAt = "2026-12-01T10:01:00.000Z",
            content = "Please approve this deployment...",
            completeness = MessageFactCompleteness.PreviewStub,
            truncated = true,
        )
        assertEquals(
            MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration,
            evaluateVersionFirstMerge(storedFull, nonBodyTruncatedThreeDots),
        )

        // Older or equal updatedAt -> KeepStored (no hydration churn).
        val stalePreview = nonBodyUntruncatedPreview.copy(updatedAt = "2026-12-01T10:00:00.000Z")
        assertEquals(
            MessageVersionMergeDecision.KeepStored,
            evaluateVersionFirstMerge(storedFull, stalePreview),
        )
    }

    @Test
    fun priority2CaseB1ActualEditTextDiffReplacesDisplayedBodyAndMarksHydration() {
        val storedFull = MessageVersionSnapshot(
            bodyRevision = "3",
            updatedAt = "2026-12-01T10:00:00.000Z",
            content = "Original body before edit",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        val editedUntruncatedPreview = MessageVersionSnapshot(
            bodyRevision = null,
            updatedAt = "2026-12-01T10:02:00.000Z",
            content = "Edited body after correction",
            completeness = MessageFactCompleteness.PreviewStub,
            truncated = false,
        )
        assertEquals(
            MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate,
            evaluateVersionFirstMerge(storedFull, editedUntruncatedPreview),
        )

        val editedTruncatedPreview = MessageVersionSnapshot(
            bodyRevision = null,
            updatedAt = "2026-12-01T10:02:00.000Z",
            content = "Edited body…",
            completeness = MessageFactCompleteness.PreviewStub,
            truncated = true,
        )
        assertEquals(
            MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate,
            evaluateVersionFirstMerge(storedFull, editedTruncatedPreview),
        )

        // Verify preview_refetch_body_diff_count telemetry hook counts changed vs unchanged accurately.
        MessageSyncEngineMetrics.resetForTests()
        assertTrue(
            MessageSyncEngineMetrics.recordPreviewRefetchResult(
                previousCanonicalBody = "Original body",
                refetchedCanonicalBody = "Edited body",
                scopeKind = "thread",
                scopeId = "t1",
                messageId = "m1",
            ),
        )
        assertFalse(
            MessageSyncEngineMetrics.recordPreviewRefetchResult(
                previousCanonicalBody = "Original\nbody",
                refetchedCanonicalBody = "Original body",
                scopeKind = "thread",
                scopeId = "t1",
                messageId = "m2",
            ),
        )
        assertEquals(1L, MessageSyncEngineMetrics.previewRefetchBodyDiffChangedCount)
        assertEquals(1L, MessageSyncEngineMetrics.previewRefetchBodyDiffUnchangedCount)
    }

    @Test
    fun priority2CaseB2CanonicalWithBodyRevisionUpgradesPreviewAndTimestampOnlyRow() {
        val storedPreview = MessageVersionSnapshot(
            bodyRevision = null,
            updatedAt = "2026-12-01T10:05:00.000Z",
            content = "Truncated preview…",
            completeness = MessageFactCompleteness.PreviewStub,
            truncated = true,
        )
        val incomingCanonical = MessageVersionSnapshot(
            bodyRevision = "1",
            updatedAt = "2026-12-01T10:00:00.000Z",
            content = "Full canonical message body",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        assertEquals(
            MessageVersionMergeDecision.AcceptIncoming(needsFullHydration = false, deletePreview = true),
            evaluateVersionFirstMerge(storedPreview, incomingCanonical),
        )
    }

    @Test
    fun priority2CaseCEditedAtBeatsUpdatedAtAndVersionlessParentPreviewNeverOverwritesCanonical() {
        val stored = MessageVersionSnapshot(
            bodyRevision = null,
            editedAt = "2026-12-01T10:05:00.000Z",
            updatedAt = "2026-12-01T10:05:00.000Z",
            content = "Edited text",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        val olderEdit = MessageVersionSnapshot(
            bodyRevision = null,
            editedAt = "2026-12-01T10:01:00.000Z",
            updatedAt = "2026-12-01T10:10:00.000Z",
            content = "Stale edit",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        assertEquals(MessageVersionMergeDecision.KeepStored, evaluateVersionFirstMerge(stored, olderEdit))

        val newerEdit = MessageVersionSnapshot(
            bodyRevision = null,
            editedAt = "2026-12-01T10:06:00.000Z",
            updatedAt = "2026-12-01T10:06:00.000Z",
            content = "Newer edit",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        assertEquals(
            MessageVersionMergeDecision.AcceptIncoming(needsFullHydration = false, deletePreview = true),
            evaluateVersionFirstMerge(stored, newerEdit),
        )

        // Versionless parentMessagePreview inserts when absent, NEVER overwrites existing canonical.
        val versionlessParent = MessageVersionSnapshot(
            content = "Parent preview",
            completeness = MessageFactCompleteness.PreviewStub,
            versionless = true,
        )
        assertEquals(
            MessageVersionMergeDecision.AcceptIncoming(needsFullHydration = false, deletePreview = false),
            evaluateVersionFirstMerge(null, versionlessParent),
        )
        assertEquals(
            MessageVersionMergeDecision.KeepStored,
            evaluateVersionFirstMerge(stored, versionlessParent),
        )
    }

    @Test
    fun priority3SameVersionPrefersHigherCompleteness() {
        val full = MessageVersionSnapshot(
            bodyRevision = "2",
            content = "Full",
            completeness = MessageFactCompleteness.CanonicalFull,
        )
        val partial = full.copy(completeness = MessageFactCompleteness.PartialRealtime)
        val preview = full.copy(completeness = MessageFactCompleteness.PreviewStub)

        assertEquals(MessageVersionMergeDecision.KeepStored, evaluateVersionFirstMerge(full, preview))
        assertEquals(MessageVersionMergeDecision.KeepStored, evaluateVersionFirstMerge(full, partial))
        assertEquals(MessageVersionMergeDecision.KeepStored, evaluateVersionFirstMerge(partial, preview))
        assertEquals(
            MessageVersionMergeDecision.MergeSameVersion(incomingWinsBody = true, deletePreview = true),
            evaluateVersionFirstMerge(preview, full),
        )
        assertEquals(
            MessageVersionMergeDecision.MergeSameVersion(incomingWinsBody = true, deletePreview = true),
            evaluateVersionFirstMerge(partial, full),
        )
    }

    @Test
    fun slock18192WireParsingAndAttachmentOnlyReplyParentFallbackInvariant() {
        // Parse an InboxItem with a thread whose latest reply is attachment-only:
        // latestActivityPreview falls back to the parent message's text, while latestActivityBodyRevision
        // is STILL the attachment-only reply's own revision ("7"), NOT parentMessageId's revision ("2")!
        val inboxJson = """
            {
              "items": [
                {
                  "kind": "thread",
                  "threadChannelId": "thread-1",
                  "parentChannelId": "chan-1",
                  "parentChannelName": "general",
                  "parentChannelType": "channel",
                  "parentMessageId": "parent-msg-1",
                  "parentMessagePreview": "Original parent question",
                  "parentMessageBodyRevision": "2",
                  "latestActivityMessageId": "reply-attach-only-9",
                  "latestActivityPreview": "Original parent question",
                  "latestActivityBodyRevision": "7",
                  "lastActivityAt": "2026-12-01T12:00:00.000Z",
                  "replyCount": 1,
                  "latestReplies": [
                    {
                      "messageId": "reply-attach-only-9",
                      "seq": 9,
                      "preview": "",
                      "senderId": "u1",
                      "senderType": "user",
                      "senderName": "Alice",
                      "createdAt": "2026-12-01T12:00:00.000Z",
                      "updatedAt": "2026-12-01T12:00:00.000Z",
                      "attachmentCount": 2,
                      "bodyRevision": "7"
                    }
                  ]
                },
                {
                  "kind": "channel",
                  "channelId": "chan-2",
                  "channelName": "eng",
                  "channelType": "channel",
                  "lastMessageId": "chan-msg-5",
                  "lastMessagePreview": "Shipped v1",
                  "lastMessageBodyRevision": 4,
                  "lastMessageAt": "2026-12-01T12:05:00.000Z"
                }
              ],
              "hasMore": false
            }
        """.trimIndent()

        val snapshot = assertNotNull(parseSharedInboxSnapshot(inboxJson))
        assertEquals(2, snapshot.items.size)

        val threadItem = snapshot.items[0]
        assertEquals("2", threadItem.parentMessageBodyRevision)
        assertEquals("7", threadItem.latestActivityBodyRevision)
        assertEquals("7", threadItem.latestReplies.single().bodyRevision)

        val channelItem = snapshot.items[1]
        assertEquals("4", channelItem.lastMessageBodyRevision, "numeric JSON bodyRevision must parse leniently")

        // Verify strict messageId -> bodyRevision binding and attachment-only reply guard:
        val threadPreviews = extractInboxItemMessagePreviews(threadItem, writtenAtMs = 5_000L)
        val parentPreview = threadPreviews.single { it.preview.id == "parent-msg-1" }
        assertEquals("channel", parentPreview.scopeKind)
        assertEquals("chan-1", parentPreview.scopeId)
        assertEquals("2", parentPreview.preview.bodyRevision, "parentMessageId MUST use parentMessageBodyRevision, NEVER latestActivityBodyRevision")
        assertEquals("Original parent question", parentPreview.preview.content)

        val replyPreview = threadPreviews.single { it.preview.id == "reply-attach-only-9" }
        assertEquals("thread", replyPreview.scopeKind)
        assertEquals("thread-1", replyPreview.scopeId)
        assertEquals("7", replyPreview.preview.bodyRevision)
        assertEquals("", replyPreview.preview.content, "attachment-only reply must keep its own empty preview, NOT parent fallback text")
        assertEquals(2, replyPreview.preview.attachmentCount)

        // Also test when latestReplies is empty on an attachment-only latest reply whose latestActivityPreview
        // echoes parentMessagePreview: MUST NOT write parent text under latestActivityMessageId!
        val fallbackOnlyItem = threadItem.copy(latestReplies = emptyList())
        val fallbackPreviews = extractInboxItemMessagePreviews(fallbackOnlyItem, writtenAtMs = 5_000L)
        assertEquals(listOf("parent-msg-1"), fallbackPreviews.map { it.preview.id })
        assertEquals("2", fallbackPreviews.single().preview.bodyRevision)

        // Verify channel lastMessageBodyRevision binding:
        val channelPreviews = extractInboxItemMessagePreviews(channelItem, writtenAtMs = 5_000L)
        assertEquals(1, channelPreviews.size)
        assertEquals("chan-msg-5", channelPreviews.single().preview.id)
        assertEquals("4", channelPreviews.single().preview.bodyRevision)

        // Verify channel thread summary parser also decodes latestReplies[].bodyRevision leniently.
        val summaryJson = """
            {
              "parent-msg-2": {
                "threadChannelId": "thread-2",
                "replyCount": 1,
                "latestReplies": [
                  {
                    "messageId": "reply-20",
                    "seq": 20,
                    "preview": "Looks good!",
                    "senderId": "u2",
                    "senderType": "user",
                    "senderName": "Bob",
                    "createdAt": "2026-12-01T12:10:00.000Z",
                    "bodyRevision": "12"
                  }
                ]
              }
            }
        """.trimIndent()
        val summaries = assertNotNull(parseChannelThreadSummaryRecord(summaryJson))
        assertEquals("12", summaries.items.single().latestReplies.single().bodyRevision)
    }

    @Test
    fun taskConversationInboxRowOmitsParentMessageBodyRevision() {
        val taskInboxJson = """
            {
              "items": [
                {
                  "kind": "task",
                  "threadChannelId": "task-chan-1",
                  "parentChannelId": "chan-1",
                  "parentChannelName": "eng",
                  "parentChannelType": "channel",
                  "taskId": "task-1",
                  "taskNumber": 7,
                  "taskTitle": "Ship Phase 1a",
                  "parentMessageBodyRevision": "5",
                  "replyCount": 0
                }
              ],
              "hasMore": false
            }
        """.trimIndent()
        val item = assertNotNull(parseSharedInboxSnapshot(taskInboxJson)).items.single()
        assertNull(item.parentMessageBodyRevision, "task titles must never carry parentMessageBodyRevision")
        assertTrue(extractInboxItemMessagePreviews(item, writtenAtMs = 1_000L).isEmpty())
    }
}
