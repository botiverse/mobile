package build.raft.app.data

import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ThreadId
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Shared-data contract tests for Codex Realtime DM voice call records (`#wg-live:#81`),
 * mirroring `botiverse/slock` `packages/shared/src/voiceCallRecord.test.ts` and
 * `packages/web/tests/voiceCallRecordFormat.test.ts`.
 */
class VoiceCallRecordTest {
    private val wireJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private fun projectActionMetadata(actionMetadataJson: String): Map<String, String> =
        wireJson.decodeFromString(WireActionCardMetadata.serializer(), actionMetadataJson)
            .toMessageItemMetadata()

    @Test
    fun deserializesValidInlineAttachmentAndNoneRecordsAndIgnoresUnknownFields() {
        val inlineJson =
            """
            {
              "kind": "voice-call-record",
              "version": 1,
              "callId": "cr_0123456789abcdef0123456789abcdef",
              "startedAt": "2026-12-15T08:21:00.000Z",
              "endedAt": "2026-12-15T08:25:18.000Z",
              "durationSec": 258,
              "endReason": "caller_hangup",
              "interrupted": false,
              "hasTranscript": true,
              "transcriptLocation": "inline",
              "turnCount": 14,
              "callerLabel": "artin",
              "agentLabel": "Jack",
              "futureExperimentalFlag": "ignored-safely"
            }
            """.trimIndent()
        val inlineMetadataMap = projectActionMetadata(inlineJson)
        assertTrue(inlineMetadataMap.keys.all(::isVoiceCallRecordMetadataKey))
        assertTrue(hasVoiceCallRecordMetadata(inlineMetadataMap))

        val inline = readVoiceCallRecordMetadataFromMetadata(inlineMetadataMap)
        assertNotNull(inline)
        assertEquals(VOICE_CALL_RECORD_VERSION, inline.version)
        assertEquals("cr_0123456789abcdef0123456789abcdef", inline.callId)
        assertEquals(258, inline.durationSec)
        assertEquals("caller_hangup", inline.endReason)
        assertFalse(inline.interrupted)
        assertTrue(inline.hasTranscript)
        assertEquals(VoiceCallTranscriptLocation.Inline, inline.transcriptLocation)
        assertEquals(14, inline.turnCount)
        assertEquals("artin", inline.callerLabel)
        assertEquals("Jack", inline.agentLabel)
        assertFalse(inline.truncated)
        assertTrue(inline.canOpenTranscript)

        val attachmentJson =
            """
            {
              "kind": "voice-call-record",
              "version": 1,
              "callId": "cr_abcdef0123456789abcdef0123456789",
              "startedAt": "2026-12-15T08:21:00.000Z",
              "endedAt": "2026-12-15T08:59:42.000Z",
              "durationSec": 2322.9,
              "endReason": "computer_disconnected",
              "interrupted": true,
              "hasTranscript": true,
              "transcriptLocation": "attachment",
              "callerLabel": "artin",
              "agentLabel": "Jack",
              "truncated": true
            }
            """.trimIndent()
        val attachment = readVoiceCallRecordMetadataFromMetadata(projectActionMetadata(attachmentJson))
        assertNotNull(attachment)
        assertEquals(2322, attachment.durationSec)
        assertTrue(attachment.interrupted)
        assertTrue(attachment.truncated)
        assertEquals(VoiceCallTranscriptLocation.Attachment, attachment.transcriptLocation)
        assertTrue(attachment.canOpenTranscript)

        val silentJson =
            """
            {
              "kind": "voice-call-record",
              "version": 1,
              "callId": "cr_11111111111111111111111111111111",
              "startedAt": "2026-12-15T08:21:00.000Z",
              "endedAt": "2026-12-15T08:21:12.000Z",
              "durationSec": 12,
              "endReason": "closed",
              "interrupted": false,
              "hasTranscript": false,
              "transcriptLocation": "none",
              "callerLabel": "artin",
              "agentLabel": "Jack"
            }
            """.trimIndent()
        val silent = readVoiceCallRecordMetadataFromMetadata(projectActionMetadata(silentJson))
        assertNotNull(silent)
        assertFalse(silent.hasTranscript)
        assertEquals(VoiceCallTranscriptLocation.None, silent.transcriptLocation)
        assertFalse(silent.canOpenTranscript)
    }

    @Test
    fun rejectsMalformedPayloadsWhilePreservingKindMarkerForGroupingAndEditLock() {
        val base =
            mapOf(
                "kind" to "\"voice-call-record\"",
                "version" to "1",
                "callId" to "\"cr_0123456789abcdef0123456789abcdef\"",
                "startedAt" to "\"2026-12-15T08:21:00.000Z\"",
                "endedAt" to "\"2026-12-15T08:25:18.000Z\"",
                "durationSec" to "258",
                "endReason" to "\"caller_hangup\"",
                "interrupted" to "false",
                "hasTranscript" to "true",
                "transcriptLocation" to "\"inline\"",
                "callerLabel" to "\"artin\"",
                "agentLabel" to "\"Jack\"",
            )
        fun withOverride(key: String, rawValue: String): String {
            val entries = base.toMutableMap()
            entries[key] = rawValue
            return entries.entries.joinToString(prefix = "{", postfix = "}") { (k, v) -> "\"$k\":$v" }
        }

        val malformedCases =
            listOf(
                withOverride("version", "2"),
                withOverride("durationSec", "-1"),
                withOverride("transcriptLocation", "\"s3\""),
                withOverride("startedAt", "\"not-a-date\""),
                withOverride("callId", "\"   \""),
                withOverride("interrupted", "\"false\""),
                withOverride("truncated", "\"yes\""),
            )
        for (raw in malformedCases) {
            val projected = projectActionMetadata(raw)
            assertTrue(hasVoiceCallRecordMetadata(projected), "kind marker preserved for $raw")
            assertNull(readVoiceCallRecordMetadataFromMetadata(projected), "expected null for malformed $raw")
        }

        assertNull(readVoiceCallRecordMetadataFromJson("""{"kind":"action-card"}"""))
    }

    @Test
    fun parsesVoiceCallIdAndActionMetadataThroughRestMessageParser() {
        val body =
            """
            {
              "messages": [
                {
                  "id": "msg-call-1",
                  "channelId": "dm-1",
                  "senderType": "user",
                  "senderId": "u-1",
                  "senderName": "artin",
                  "messageType": "chat",
                  "content": "Voice call · 4:18 (2026-12-15 08:21–08:25 UTC)\n\n[00:08] artin: hello\n[00:15] Jack: hi",
                  "createdAt": "2026-12-15T08:25:18.000Z",
                  "voiceCallId": "01234567-89ab-cdef-0123-456789abcdef",
                  "actionMetadata": {
                    "kind": "voice-call-record",
                    "version": 1,
                    "callId": "cr_0123456789abcdef0123456789abcdef",
                    "startedAt": "2026-12-15T08:21:00.000Z",
                    "endedAt": "2026-12-15T08:25:18.000Z",
                    "durationSec": 258,
                    "endReason": "caller_hangup",
                    "interrupted": false,
                    "hasTranscript": true,
                    "transcriptLocation": "inline",
                    "callerLabel": "artin",
                    "agentLabel": "Jack",
                    "unknownFutureField": 42
                  }
                }
              ],
              "historyLimited": false
            }
            """.trimIndent()
        val payload = parseSharedChannelMessages(body, ThreadId("dm-1"))
        assertEquals(1, payload.messages.size)
        val message = payload.messages.single()
        assertEquals("01234567-89ab-cdef-0123-456789abcdef", message.voiceCallId)
        val record = readVoiceCallRecordMetadataFromMetadata(message.metadata)
        assertNotNull(record)
        assertEquals("cr_0123456789abcdef0123456789abcdef", record.callId)
        assertEquals(VoiceCallTranscriptLocation.Inline, record.transcriptLocation)
    }

    @Test
    fun formatsDurationsAndOffsetsMatchingSharedContract() {
        assertEquals("0:00", formatVoiceCallDuration(-5))
        assertEquals("0:00", formatVoiceCallDuration(0))
        assertEquals("0:12", formatVoiceCallDuration(12))
        assertEquals("4:18", formatVoiceCallDuration(258))
        assertEquals("1:02:15", formatVoiceCallDuration(3735))

        assertEquals("00:00", formatVoiceCallOffset(-1))
        assertEquals("00:08", formatVoiceCallOffset(8))
        assertEquals("1:02:15", formatVoiceCallOffset(3735))
    }

    @Test
    fun parsesCanonicalTranscriptLinesAndFallsBackCleanlyOnUnparsedText() {
        val raw =
            """
            Voice call · 1:02:15 (2026-12-15 08:21–09:23 UTC)

            [00:08] artin: Check @Tenny PR logs
            [00:15] Jack: Looking into it right now.
            [1:02:10] Guest: Joining briefly
            [1:02:12] artin:   

            (Note: transcript exceeded the 200,000-character limit and was truncated.)
            """.trimIndent()
        val turns = parseVoiceCallTranscript(raw, callerLabel = "artin", agentLabel = "Jack")
        assertEquals(
            listOf(
                VoiceCallTranscriptTurn("00:08", 8, "artin", VoiceCallTranscriptRole.Caller, "Check @Tenny PR logs"),
                VoiceCallTranscriptTurn("00:15", 15, "Jack", VoiceCallTranscriptRole.Agent, "Looking into it right now."),
                VoiceCallTranscriptTurn("1:02:10", 3730, "Guest", VoiceCallTranscriptRole.Unknown, "Joining briefly"),
            ),
            turns,
        )

        // Unstructured / unparsed transcript text yields empty turn list so UI uses plain-text fallback.
        val unparsed = "Raw multiline notes\nwithout canonical timestamps"
        assertEquals(emptyList(), parseVoiceCallTranscript(unparsed, callerLabel = "artin", agentLabel = "Jack"))
    }

    @Test
    fun findsLinkedTranscriptAttachmentPreferringCanonicalFilename() {
        assertNull(findVoiceCallTranscriptAttachment(emptyList()))

        val exact =
            findVoiceCallTranscriptAttachment(
                listOf(
                    Attachment(id = AttachmentId("a1"), name = "notes.txt", mimeType = "text/plain", sizeBytes = 10, sizeLabel = ""),
                    Attachment(id = AttachmentId("a2"), name = VOICE_CALL_RECORD_TRANSCRIPT_FILENAME, mimeType = "text/plain", sizeBytes = 20, sizeLabel = ""),
                ),
            )
        assertEquals(AttachmentId("a2"), exact?.id)

        val fallback =
            findVoiceCallTranscriptAttachment(
                listOf(
                    Attachment(id = AttachmentId("a1"), name = "photo.png", mimeType = "image/png", sizeBytes = 10, sizeLabel = ""),
                    Attachment(id = AttachmentId("a3"), name = "transcript.txt", mimeType = "text/plain; charset=utf-8", sizeBytes = 50, sizeLabel = ""),
                ),
            )
        assertEquals(AttachmentId("a3"), fallback?.id)
    }

    @Test
    fun searchesAndHighlightsLiteralQueriesAcrossSpeakerAndText() {
        assertEquals(
            listOf(VoiceCallHighlightSegment("Check TURN metrics", match = false)),
            splitVoiceCallHighlightSegments("Check TURN metrics", ""),
        )
        assertEquals(
            listOf(
                VoiceCallHighlightSegment("Check ", match = false),
                VoiceCallHighlightSegment("TURN", match = true),
                VoiceCallHighlightSegment(" and ", match = false),
                VoiceCallHighlightSegment("turn", match = true),
                VoiceCallHighlightSegment(" again", match = false),
            ),
            splitVoiceCallHighlightSegments("Check TURN and turn again", "turn"),
        )
        assertEquals(2, countVoiceCallHighlightMatches("Check TURN and turn again", "turn"))
        assertEquals(1, countVoiceCallHighlightMatches("regex [chars] (test)", "[chars]"))

        val indexed =
            listOf(
                IndexedVoiceCallTurn(
                    VoiceCallTranscriptTurn("00:08", 8, "artin", VoiceCallTranscriptRole.Caller, "Check TURN metrics"),
                    originalIndex = 0,
                ),
                IndexedVoiceCallTurn(
                    VoiceCallTranscriptTurn("00:15", 15, "Jack", VoiceCallTranscriptRole.Agent, "Jack checked turn latency"),
                    originalIndex = 1,
                ),
            )
        val matched = filterVoiceCallTranscriptTurns(indexed, "jack")
        assertEquals(listOf(1), matched.map { it.originalIndex })
        assertEquals(
            2,
            totalVoiceCallTranscriptMatches(
                filteredTurns = matched,
                rawTranscriptText = "",
                hasUnparsedFallback = false,
                rawQuery = "jack",
            ),
        )
        assertEquals(
            2,
            totalVoiceCallTranscriptMatches(
                filteredTurns = emptyList(),
                rawTranscriptText = "Fallback line with TURN and turn",
                hasUnparsedFallback = true,
                rawQuery = "turn",
            ),
        )
    }
}
