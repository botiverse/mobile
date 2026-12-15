package build.raft.app.thread

import build.raft.app.data.SharedMessageTranslationSettings
import build.raft.app.data.TranslationModePreference
import build.raft.app.data.VOICE_CALL_RECORD_TRANSCRIPT_FILENAME
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.toMessageItemMetadata
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat24Hour
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Thread-layer behavioral tests for Codex Realtime DM voice call records (`#wg-live:#81`):
 * - Message grouping always breaks around voice call records.
 * - Edit is hidden while Delete for everyone and Hide for me remain available.
 * - Raw `call-transcript.txt` attachment chips are suppressed under the call card.
 * - Transcript viewer auto-closes when the backing message is deleted, retracted, or hidden.
 */
class ThreadVoiceCallRecordTest {
    private val wireJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val created = "2026-12-15T08:25:00.000Z"
    private val until = "2026-12-15T08:27:00.000Z"
    private val createdMillis = parseRaftTimestampEpochMillisOrNull(created)!!

    private fun validCallMetadata(
        transcriptLocation: String = "inline",
        hasTranscript: Boolean = true,
        interrupted: Boolean = false,
    ): Map<String, String> =
        wireJson.decodeFromString(
            WireActionCardMetadata.serializer(),
            """
            {
              "kind": "voice-call-record",
              "version": 1,
              "callId": "cr_0123456789abcdef0123456789abcdef",
              "startedAt": "2026-12-15T08:21:00.000Z",
              "endedAt": "2026-12-15T08:25:18.000Z",
              "durationSec": 258,
              "endReason": "caller_hangup",
              "interrupted": $interrupted,
              "hasTranscript": $hasTranscript,
              "transcriptLocation": "$transcriptLocation",
              "callerLabel": "artin",
              "agentLabel": "Jack"
            }
            """.trimIndent(),
        ).toMessageItemMetadata()

    private fun dmMessage(
        id: String,
        minute: Int,
        metadata: Map<String, String> = emptyMap(),
        voiceCallId: String? = null,
        isOwn: Boolean = true,
        deletedAt: String? = null,
        hiddenForMe: Boolean = false,
    ): RaftThreadMessageItem {
        val ts = "2026-12-15T08:${minute.toString().padStart(2, '0')}:00.000Z"
        return RaftThreadMessageItem(
            id = id,
            authorId = "user-artin",
            authorName = "artin",
            authorKind = "human",
            isOwn = isOwn,
            timestampLabel = ts,
            createdAtEpochMillis = parseRaftTimestampEpochMillisOrNull(ts),
            mutableUntil = until,
            body = "Voice call · 4:18",
            metadata = metadata,
            voiceCallId = voiceCallId,
            deletedAt = deletedAt,
            hiddenForMe = hiddenForMe,
        )
    }

    @Test
    fun voiceCallRecordsAlwaysBreakGroupingRuns() {
        val callMeta = validCallMetadata()
        val typedBefore = dmMessage("typed-before", 20)
        val typedBefore2 = dmMessage("typed-before-2", 21)
        val call1 = dmMessage("call-1", 22, metadata = callMeta)
        val call2 = dmMessage("call-2", 23, metadata = callMeta)
        val typedAfter = dmMessage("typed-after", 24)
        val callByIdOnly = dmMessage("call-3", 25, voiceCallId = "01234567-89ab-cdef-0123-456789abcdef")

        assertTrue(
            shouldSuppressCompactThreadAuthor(typedBefore, typedBefore2, localOffsetMinutes = 0),
            "ordinary consecutive messages still group",
        )
        assertFalse(
            shouldSuppressCompactThreadAuthor(typedBefore2, call1, localOffsetMinutes = 0),
            "call record does not merge beneath preceding typed message",
        )
        assertFalse(
            shouldSuppressCompactThreadAuthor(call1, call2, localOffsetMinutes = 0),
            "consecutive call records each keep their own header",
        )
        assertFalse(
            shouldSuppressCompactThreadAuthor(call2, typedAfter, localOffsetMinutes = 0),
            "typed message after call record opens a fresh group",
        )
        assertFalse(
            shouldSuppressCompactThreadAuthor(typedAfter, callByIdOnly, localOffsetMinutes = 0),
            "voiceCallId-only row also breaks grouping",
        )
    }

    @Test
    fun hidesEditWhilePreservingDeleteAndHideForMeOnVoiceCallRecords() {
        val now = createdMillis + 1_000L
        val byMetadata = dmMessage("call-meta", 25, metadata = validCallMetadata())
        val byVoiceCallId = dmMessage("call-id", 25, voiceCallId = "01234567-89ab-cdef-0123-456789abcdef")
        val ordinary = dmMessage("normal", 25)

        val metaAbility = threadMessageMutationAbility(byMetadata, now, canPost = true, hideForMeAvailable = true)
        assertFalse(metaAbility.edit, "voice call record must never be editable")
        assertTrue(metaAbility.deleteForEveryone, "voice call record remains deletable within window")
        assertTrue(metaAbility.hideForMe, "voice call record remains hideable for me")

        val idAbility = threadMessageMutationAbility(byVoiceCallId, now, canPost = true, hideForMeAvailable = true)
        assertFalse(idAbility.edit, "voiceCallId message must never be editable")
        assertTrue(idAbility.deleteForEveryone, "voiceCallId message remains deletable within window")
        assertTrue(idAbility.hideForMe)

        val normalAbility = threadMessageMutationAbility(ordinary, now, canPost = true, hideForMeAvailable = true)
        assertTrue(normalAbility.edit, "ordinary own message stays editable")
    }

    @Test
    fun disablesQuoteAndTranslationOnVoiceCallRecords() {
        val call = dmMessage("call-1", 25, metadata = validCallMetadata(), isOwn = false)
        assertFalse(call.canQuoteReply())
        val settings =
            SharedMessageTranslationSettings(
                loaded = true,
                serverTranslationEnabled = true,
                providerAvailable = true,
                translationMode = TranslationModePreference.Default,
                effectiveLanguage = "zh-CN",
            )
        assertFalse(call.isTranslationEligible(settings))
    }

    @Test
    fun suppressesRawTranscriptAttachmentChipUnderValidCallRecordCard() {
        val validMeta = validCallMetadata(transcriptLocation = "attachment")
        assertTrue(shouldSuppressVoiceCallRecordAttachments(validMeta))
        assertFalse(shouldSuppressVoiceCallRecordAttachments(validMeta, isRetracted = true))
        assertFalse(shouldSuppressVoiceCallRecordAttachments(validMeta, richContentEnabled = false))
        assertFalse(shouldSuppressVoiceCallRecordAttachments(emptyMap()))

        val attachments =
            listOf(
                RaftThreadAttachmentItem(id = "att-1", name = "notes.txt", mimeType = "text/plain", sizeBytes = 24),
                RaftThreadAttachmentItem(
                    id = "att-2",
                    name = VOICE_CALL_RECORD_TRANSCRIPT_FILENAME,
                    mimeType = "text/plain",
                    sizeBytes = 9_420,
                ),
            )
        assertEquals("att-2", findThreadVoiceCallTranscriptAttachment(attachments)?.id)
        assertNull(
            findThreadVoiceCallTranscriptAttachment(
                listOf(RaftThreadAttachmentItem(id = "att-img", name = "photo.png", mimeType = "image/png", sizeBytes = 100)),
            ),
        )
    }

    @Test
    fun autoClosesTranscriptViewerWhenBackingMessageIsDeletedRetractedOrHidden() {
        val liveCall = dmMessage("call-1", 25, metadata = validCallMetadata())
        assertFalse(
            shouldCloseVoiceCallRecordViewer(
                targetMessageId = "call-1",
                liveMessage = liveCall,
                isPendingLocalDelete = false,
                sawLiveMessageInTimeline = true,
                timelineHasLoadedMessages = true,
            ),
        )
        assertTrue(
            shouldCloseVoiceCallRecordViewer(
                targetMessageId = "call-1",
                liveMessage = liveCall,
                isPendingLocalDelete = true,
                sawLiveMessageInTimeline = true,
                timelineHasLoadedMessages = true,
            ),
            "pending local delete closes viewer immediately",
        )
        assertTrue(
            shouldCloseVoiceCallRecordViewer(
                targetMessageId = "call-1",
                liveMessage = liveCall.copy(deletedAt = "2026-12-15T08:26:00.000Z"),
                isPendingLocalDelete = false,
                sawLiveMessageInTimeline = true,
                timelineHasLoadedMessages = true,
            ),
            "retracted message closes viewer",
        )
        assertTrue(
            shouldCloseVoiceCallRecordViewer(
                targetMessageId = "call-1",
                liveMessage = liveCall.copy(hiddenForMe = true),
                isPendingLocalDelete = false,
                sawLiveMessageInTimeline = true,
                timelineHasLoadedMessages = true,
            ),
            "hiddenForMe message closes viewer",
        )
        assertTrue(
            shouldCloseVoiceCallRecordViewer(
                targetMessageId = "call-1",
                liveMessage = null,
                isPendingLocalDelete = false,
                sawLiveMessageInTimeline = true,
                timelineHasLoadedMessages = true,
            ),
            "message disappearing from loaded timeline closes viewer",
        )
    }

    @Test
    fun formatsLocalClockRangeForCardMetadata() {
        val utcContext = RaftTimeContext(localOffsetMinutes = 0, timeFormat = RaftTimeFormat24Hour)
        assertEquals(
            "08:21 – 08:25",
            formatVoiceCallLocalTimeRange(
                startedAt = "2026-12-15T08:21:00.000Z",
                endedAt = "2026-12-15T08:25:18.000Z",
                timeContext = utcContext,
            ),
        )
    }
}
