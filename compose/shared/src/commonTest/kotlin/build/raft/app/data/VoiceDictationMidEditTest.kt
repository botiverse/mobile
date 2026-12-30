package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(RaftCoreInternalApi::class)
class VoiceDictationMidEditTest {
    @Test
    fun editBeforeSpanShiftsSpanAndProvisionalRangeAndKeepsUpdating() {
        val span = VoiceDictationComposerSpan(baseText = "Hi ", insertStart = 3, insertEnd = 3)
        val first = assertNotNull(span.applyText("hello", stableLen = 0))
        assertEquals("Hi hello", first.composerText)
        assertEquals(VoiceDictationTextRange(3, 8), span.lastProvisionalRange)

        // User inserts "Note: " strictly before the dictated span.
        span.onUserEditedComposer("Note: Hi hello", selectionStart = 6, selectionEnd = 6)
        assertFalse(span.ignoreSubsequentText)
        assertEquals(VoiceDictationTextRange(9, 14), span.lastProvisionalRange)

        val second = assertNotNull(span.applyText("hello world", stableLen = 6))
        assertEquals("Note: Hi hello world", second.composerText)
        assertEquals(VoiceDictationTextRange(15, 20), second.provisionalRange)
    }

    @Test
    fun appendAfterSpanPreservesSuffixAndKeepsUpdatingSpan() {
        val span = VoiceDictationComposerSpan(baseText = "")
        assertEquals("hello", assertNotNull(span.applyText("hello", stableLen = 0)).composerText)

        // User types "!" strictly after the dictated span.
        span.onUserEditedComposer("hello!", selectionStart = 6, selectionEnd = 6)
        assertFalse(span.ignoreSubsequentText)
        assertEquals(VoiceDictationTextRange(0, 5), span.lastProvisionalRange)

        val next = assertNotNull(span.applyText("hello world", stableLen = 11))
        assertEquals("hello world!", next.composerText)
        assertNull(next.provisionalRange)
    }

    @Test
    fun editInsideSpanFreezesDeliveredPrefixAndAppendsNewSpeechCleanly() {
        val span = VoiceDictationComposerSpan(baseText = "")
        assertEquals("hello world", assertNotNull(span.applyText("hello world", stableLen = 6)).composerText)

        // User fixes a word inside the dictated span.
        span.onUserEditedComposer("hello Raft", selectionStart = 10, selectionEnd = 10)
        assertFalse(span.ignoreSubsequentText)
        assertEquals("hello world", span.frozenServerText)
        assertNull(span.lastProvisionalRange)

        // Server delivers cumulative snapshot with newly spoken tail.
        val appended = assertNotNull(span.applyText("hello world today", stableLen = 12))
        assertEquals("hello Raft today", appended.composerText)
        assertEquals(VoiceDictationTextRange(11, 16), appended.provisionalRange)
    }

    @Test
    fun clearComposerMidRecordingNeverResurrectsClearedSpeechAndAppendsNewSpeech() {
        val span = VoiceDictationComposerSpan(baseText = "")
        assertEquals("old phrase", assertNotNull(span.applyText("old phrase", stableLen = 10)).composerText)

        span.onUserEditedComposer("", selectionStart = 0, selectionEnd = 0)
        assertFalse(span.ignoreSubsequentText)
        assertEquals("old phrase", span.frozenServerText)

        // Duplicate/unchanged server snapshot is a no-op (never resurrects "old phrase").
        assertNull(span.applyText("old phrase", stableLen = 10))
        assertEquals("", span.lastComposerText)

        // New speech after clearing lands cleanly from index 0 (absorbing boundary comma/space).
        val fresh = assertNotNull(span.applyText("old phrase, fresh start", stableLen = 12))
        assertEquals("fresh start", fresh.composerText)
    }

    @Test
    fun detachedRefinedRewriteWithPunctuationOrCaseKeepsOnlyNewTail() {
        val span = VoiceDictationComposerSpan(baseText = "")
        assertEquals("你好世界", assertNotNull(span.applyText("你好世界", stableLen = 4)).composerText)

        // User edits inside CJK text.
        span.onUserEditedComposer("你好朋友", selectionStart = 4, selectionEnd = 4)
        assertEquals("你好世界", span.frozenServerText)

        // Server refines frozen prefix with punctuation and appends new clause.
        val refined = assertNotNull(span.applyText("你好，世界。今天天气很好", stableLen = 12, refined = true))
        assertEquals("你好朋友今天天气很好", refined.composerText)
        assertNull(refined.provisionalRange)
    }

    @Test
    fun httpFallbackStripsDetachedFrozenPrefix() {
        val span = VoiceDictationComposerSpan(baseText = "")
        assertEquals("first part", assertNotNull(span.applyText("first part", stableLen = 10)).composerText)
        span.onUserEditedComposer("edited first part", selectionStart = 17, selectionEnd = 17)

        assertEquals(
            "second part.",
            span.stripDetachedFallbackPrefix("First part. second part."),
        )
        val fallbackApplied = assertNotNull(span.applyText("First part. second part.", stableLen = 24, refined = true))
        assertEquals("edited first part second part.", fallbackApplied.composerText)
    }

    @Test
    fun postStopManualEditStillLatchesAndBlocksLateRefines() {
        val span = VoiceDictationComposerSpan(baseText = "")
        assertEquals("draft", assertNotNull(span.applyText("draft", stableLen = 5)).composerText)

        span.markStopping()
        span.onUserEditedComposer("draft edited after stop", selectionStart = 23, selectionEnd = 23)
        assertTrue(span.ignoreSubsequentText)
        assertNull(span.applyText("Draft.", stableLen = 6, refined = true))
    }

    @Test
    fun discardProvisionalAfterManualEditDoesNotResurrectInitialSelectedText() {
        val span = VoiceDictationComposerSpan(baseText = "hello bad world", insertStart = 6, insertEnd = 9)
        assertEquals("hello good world", assertNotNull(span.applyText("good", stableLen = 0)).composerText)
        span.onUserEditedComposer("hello great world", selectionStart = 11, selectionEnd = 11)
        assertEquals("hello great next world", assertNotNull(span.applyText("good next", stableLen = 4)).composerText)
        val discarded = assertNotNull(span.discardProvisional())
        assertEquals("hello great world", discarded.composerText)
    }
}
