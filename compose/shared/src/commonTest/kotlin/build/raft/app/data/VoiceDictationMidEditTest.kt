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
    fun editBeforeSpanShiftsSpanAndProvisionalRangeAndPreservesCaret() {
        val span = VoiceDictationComposerSpan(baseText = "Hi ", insertStart = 3, insertEnd = 3)
        val first = assertNotNull(span.applyText("hello", stableLen = 0))
        assertEquals("Hi hello", first.composerText)
        assertEquals(VoiceDictationTextRange(3, 8), span.lastProvisionalRange)

        // User inserts "Note: " strictly before the dictated span and leaves caret at 6.
        span.onUserEditedComposer("Note: Hi hello", selectionStart = 6, selectionEnd = 6)
        assertFalse(span.ignoreSubsequentText)
        assertEquals(VoiceDictationTextRange(9, 14), span.lastProvisionalRange)

        val second = assertNotNull(span.applyText("hello world", stableLen = 6))
        assertEquals("Note: Hi hello world", second.composerText)
        assertEquals(VoiceDictationTextRange(15, 20), second.provisionalRange)
        // Caret before span stays at 6 instead of being yanked to textEnd (20).
        assertEquals(6, second.caretOffset)
        assertEquals(6, second.selectionEndOffset)
    }

    @Test
    fun appendAfterSpanPreservesSuffixShiftsCaretAndKeepsUpdatingSpan() {
        val span = VoiceDictationComposerSpan(baseText = "")
        assertEquals("hello", assertNotNull(span.applyText("hello", stableLen = 0)).composerText)

        // User types "!" strictly after the dictated span, leaving caret after "!" (6).
        span.onUserEditedComposer("hello!", selectionStart = 6, selectionEnd = 6)
        assertFalse(span.ignoreSubsequentText)
        assertEquals(VoiceDictationTextRange(0, 5), span.lastProvisionalRange)

        val next = assertNotNull(span.applyText("hello world", stableLen = 11))
        assertEquals("hello world!", next.composerText)
        assertNull(next.provisionalRange)
        // Caret stays after "!" (shifted from 6 by +6 -> 12).
        assertEquals(12, next.caretOffset)
        assertEquals(12, next.selectionEndOffset)
    }

    @Test
    fun discardProvisionalAfterDetachedEditKeepsConfirmedPostEditTailIntact() {
        val span = VoiceDictationComposerSpan(baseText = "")
        assertEquals("first sentence", assertNotNull(span.applyText("first sentence", stableLen = 14)).composerText)

        // User edits inside the delivered text -> freezes "first sentence".
        span.onUserEditedComposer("edited first", selectionStart = 12, selectionEnd = 12)
        // Subsequent speech has a confirmed part ("ok") and provisional part ("draft").
        val live = assertNotNull(span.applyText("first sentence ok draft", stableLen = 17))
        assertEquals("edited first ok draft", live.composerText)
        assertEquals(VoiceDictationTextRange(15, 21), live.provisionalRange)
        assertEquals(
            VoiceDictationTextRange(16, 21),
            trimVoiceDictationProvisionalRange(live.composerText, live.provisionalRange),
        )

        // discardProvisional keeps confirmed "ok" without double-running detached extraction.
        val trimmed = assertNotNull(span.discardProvisional())
        assertEquals("edited first ok", trimmed.composerText)
        assertNull(trimmed.provisionalRange)
    }

    @Test
    fun crossBoundaryRefineShrinkWithTrailingSpaceSuffixDoesNotDuplicateChars() {
        val span = VoiceDictationComposerSpan(baseText = "Draft: end", insertStart = 7, insertEnd = 7)
        // Inserts "hi" with trailing space before "end" -> "Draft: hi end".
        assertEquals("Draft: hi end", assertNotNull(span.applyText("hi", stableLen = 2)).composerText)

        // User edits inside "hi" -> freezes "hi", suffix "end" preserved.
        span.onUserEditedComposer("Draft: hey end", selectionStart = 10, selectionEnd = 10)
        // New speech adds "trip tomorrow" with auto trailing space before "end".
        assertEquals(
            "Draft: hey trip tomorrow end",
            assertNotNull(span.applyText("hi trip tomorrow", stableLen = 7)).composerText,
        )
        // Cross-boundary refine rewrites the frozen prefix ("hi" -> "Hello") so normalized prefix does
        // not match, triggering the refine-shrink branch with trailingSpace before "end".
        val shrunk = assertNotNull(span.applyText("Hello! Trip tomorrow", stableLen = 12, refined = true))
        assertEquals("Draft: hey trip tomorrow end", shrunk.composerText)
    }

    @Test
    fun imeCompositionBuffersSnapshotsAndReplaysAfterCommit() {
        val span = VoiceDictationComposerSpan(baseText = "")
        assertEquals("你好", assertNotNull(span.applyText("你好", stableLen = 2)).composerText)

        span.onImeCompositionChanged(composing = true)
        assertNull(span.applyText("你好世界", stableLen = 4))
        // User commits IME edit inside the span while snapshots were buffered.
        span.onUserEditedComposer("您好", selectionStart = 2, selectionEnd = 2)
        val replayed = assertNotNull(span.onImeCompositionChanged(composing = false))
        assertEquals("您好世界", replayed.composerText)
        assertNull(replayed.provisionalRange)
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
        // Edit inside the delivered span so "first part" is frozen (a pure prefix insertion shifts instead of detaching).
        span.onUserEditedComposer("edited part", selectionStart = 11, selectionEnd = 11)

        assertEquals(
            "second part.",
            span.stripDetachedFallbackPrefix("First part. second part."),
        )
        val fallbackApplied = assertNotNull(span.applyText("First part. second part.", stableLen = 24, refined = true))
        assertEquals("edited part second part.", fallbackApplied.composerText)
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
