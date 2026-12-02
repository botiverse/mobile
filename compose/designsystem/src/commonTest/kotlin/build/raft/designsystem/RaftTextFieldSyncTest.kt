package build.raft.designsystem

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import build.raft.designsystem.components.RaftTextFieldSync
import build.raft.designsystem.components.RaftTextFieldSync.Outcome
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The controlled-value bridge behind every Raft text field (task #69). The editor state here is a
 * plain variable standing in for the TextFieldState, so IME compositions can be set directly.
 */
class RaftTextFieldSyncTest {
    private class Harness(initial: TextFieldValue, compareSelection: Boolean) {
        var editor: TextFieldValue = initial
        val writes = mutableListOf<TextFieldValue>()
        val reports = mutableListOf<TextFieldValue>()
        val sync =
            RaftTextFieldSync(
                initial = initial,
                compareSelection = compareSelection,
                read = { editor },
                // A programmatic edit ends the IME composition, as TextFieldState.edit does.
                write = { next ->
                    writes += next
                    editor = next.copy(composition = null)
                },
            )

        fun reconcile(owner: TextFieldValue): Outcome = sync.reconcile(owner, onUserEdit = { reports += it })
    }

    private fun composing(text: String, start: Int = 0) =
        TextFieldValue(text, selection = TextRange(text.length), composition = TextRange(start, text.length))

    private fun committed(text: String) = TextFieldValue(text, selection = TextRange(text.length))

    @Test
    fun pinyinCompositionIsReportedAndNeverWrittenBack() {
        val h = Harness(committed(""), compareSelection = true)
        var owner = committed("")
        // "k", "kr", "k r yi" while the candidate bar is up; the owner accepts each report.
        listOf("k", "kr", "k r yi").forEach { marked ->
            h.editor = composing(marked)
            assertEquals(Outcome.Reported, h.reconcile(owner))
            owner = h.reports.last()
            assertEquals(Outcome.Idle, h.reconcile(owner))
        }
        // The user picks the candidate: the IME replaces the marked text and ends the composition.
        h.editor = committed("可以")
        assertEquals(Outcome.Reported, h.reconcile(owner))
        owner = h.reports.last()
        assertEquals(Outcome.Idle, h.reconcile(owner))

        assertEquals(listOf("k", "kr", "k r yi", "可以"), h.reports.map { it.text })
        assertEquals(TextRange(0, 6), h.reports[2].composition)
        assertEquals(emptyList(), h.writes)
    }

    @Test
    fun anOwnerThatHasNotAnsweredYetDoesNotResetTheComposition() {
        val h = Harness(committed(""), compareSelection = false)
        h.editor = composing("k")
        assertEquals(Outcome.Reported, h.reconcile(committed("")))
        // The owner (a store updated through a flow) still shows "" on the next frames.
        repeat(3) { assertEquals(Outcome.Deferred, h.reconcile(committed(""))) }
        // It catches up.
        assertEquals(Outcome.Idle, h.reconcile(committed("k")))
        assertEquals(emptyList(), h.writes)
    }

    @Test
    fun aNewOwnerValueIsPushedEvenWhileComposing() {
        val h = Harness(committed("hello"), compareSelection = true)
        h.editor = TextFieldValue("hello wor", TextRange(9), composition = TextRange(6, 9))
        h.reconcile(committed("hello"))
        val reported = h.reports.single()
        assertEquals(Outcome.Idle, h.reconcile(reported))

        // Send clears the composer while Gboard still composes "wor".
        assertEquals(Outcome.Pushed, h.reconcile(committed("")))
        assertEquals(committed(""), h.editor)
        assertEquals(1, h.reports.size)
    }

    @Test
    fun aRejectedEditIsUndoneOnceTheOwnerHadTimeToAnswer() {
        val h = Harness(committed("abc"), compareSelection = false)
        // A three-character cap: the owner keeps "abc".
        h.editor = committed("abcd")
        assertEquals(Outcome.Reported, h.reconcile(committed("abc")))
        assertEquals(Outcome.Recheck, h.reconcile(committed("abc")))
        assertEquals(Outcome.Pushed, h.reconcile(committed("abc")))
        assertEquals("abc", h.editor.text)
        assertEquals(listOf("abcd"), h.reports.map { it.text })
    }

    @Test
    fun handleDragSelectionChangesReachTheOwnerAndAreNeverReverted() {
        // A double tap selects "beta", then the end handle extends it, the start handle extends it
        // further, and the end handle shrinks it back; each frame the owner answers with the value.
        val text = "alpha beta gamma"
        val h = Harness(TextFieldValue(text, TextRange(text.length)), compareSelection = true)
        var owner = h.editor
        listOf(TextRange(6, 10), TextRange(6, 13), TextRange(6, 16), TextRange(0, 16), TextRange(0, 8)).forEach { range ->
            h.editor = TextFieldValue(text, range)
            assertEquals(Outcome.Reported, h.reconcile(owner), "selection $range")
            owner = h.reports.last()
            assertEquals(Outcome.Idle, h.reconcile(owner), "selection $range")
        }
        assertEquals(listOf(TextRange(6, 10), TextRange(6, 13), TextRange(6, 16), TextRange(0, 16), TextRange(0, 8)), h.reports.map { it.selection })
        assertEquals(emptyList(), h.writes)
        assertEquals(TextRange(0, 8), h.editor.selection)
    }

    @Test
    fun aMentionInsertMovesTheCaretWithTheText() {
        val h = Harness(committed("hi @al"), compareSelection = true)
        val inserted = TextFieldValue("hi @alice ", TextRange(10))
        assertEquals(Outcome.Pushed, h.reconcile(inserted))
        assertEquals(inserted, h.editor)
    }
    @Test
    fun anOwnerSeveralEditsBehindNeverResetsAKoreanSyllable() {
        // Task #proj-mobile:#519: Korean 2-set ㅍ ㅡ ㄹ ㅗ into a store-backed answer. The store's value
        // comes back two edits late; each late echo used to be pushed as a new value, ending the
        // composition and splitting the syllable ("프롬ㅗ").
        val h = Harness(committed(""), compareSelection = false)
        val marked = listOf(composing("ㅍ"), composing("프"), composing("플"), composing("프로", start = 1))
        var owner = committed("")
        marked.forEachIndexed { i, value ->
            h.editor = value
            assertEquals(Outcome.Reported, h.reconcile(owner))
            if (i >= 2) owner = committed(marked[i - 2].text)
            assertEquals(Outcome.Deferred, h.reconcile(owner), "echo of ${owner.text} while composing ${value.text}")
        }
        owner = committed("플")
        assertEquals(Outcome.Deferred, h.reconcile(owner))
        owner = committed("프로")
        assertEquals(Outcome.Idle, h.reconcile(owner))

        assertEquals(emptyList(), h.writes)
        assertEquals(listOf("ㅍ", "프", "플", "프로"), h.reports.map { it.text })
        assertEquals(TextRange(1, 2), h.editor.composition)
    }

    @Test
    fun anEditUndoneBeforeTheOwnerAnsweredIsStillReported() {
        val h = Harness(committed(""), compareSelection = false)
        h.editor = committed("a")
        assertEquals(Outcome.Reported, h.reconcile(committed("")))
        // Deleted again while the owner still shows "": reported, or the late "a" would win.
        h.editor = committed("")
        assertEquals(Outcome.Reported, h.reconcile(committed("")))
        assertEquals(Outcome.Recheck, h.reconcile(committed("a")))
        assertEquals(Outcome.Idle, h.reconcile(committed("")))
        assertEquals(listOf("a", ""), h.reports.map { it.text })
        assertEquals(emptyList(), h.writes)
    }

    @Test
    fun anOwnerThatStopsAtAnEarlierEditIsAnsweredOnceItHadTime() {
        // A two-character cap behind a slow store: "a", "ab", "abc" go out, "ab" is where it stays.
        val h = Harness(committed(""), compareSelection = false)
        listOf("a", "ab", "abc").forEach {
            h.editor = committed(it)
            assertEquals(Outcome.Reported, h.reconcile(committed("")))
        }
        assertEquals(Outcome.Recheck, h.reconcile(committed("a")))
        assertEquals(Outcome.Recheck, h.reconcile(committed("ab")))
        assertEquals(Outcome.Pushed, h.reconcile(committed("ab")))
        assertEquals("ab", h.editor.text)
    }
    @Test
    fun anOwnerRewritingAComposingEditGetsItOnceTheSyllableIsDone() {
        // A server slug field (web toServerSlug: lowercase, anything else a hyphen) typed in Korean 2-set.
        fun slug(text: String) = text.lowercase().replace(Regex("[^a-z0-9-]"), "-")
        val h = Harness(committed("abc"), compareSelection = false)
        var owner = committed("abc")
        listOf(composing("abcㅎ", start = 3), composing("abc하", start = 3), composing("abc한", start = 3)).forEach { marked ->
            h.editor = marked
            assertEquals(Outcome.Reported, h.reconcile(owner))
            owner = committed(slug(h.reports.last().text))
            assertEquals(Outcome.Deferred, h.reconcile(owner), "rewrite of ${marked.text} held while composing")
            assertEquals(marked, h.editor)
        }
        assertEquals(emptyList(), h.writes)
        // The IME commits the syllable: now the owner's rule applies.
        h.editor = committed("abc한")
        // Its answer did not move since the last edit, so it gets the one frame any answer gets.
        assertEquals(Outcome.Recheck, h.reconcile(owner))
        assertEquals(Outcome.Pushed, h.reconcile(owner))
        assertEquals("abc-", h.editor.text)
    }

    @Test
    fun aCapAtTheLimitDoesNotSplitTheLastSyllable() {
        // At most 3 characters: "가나" + ㄷ ㅏ composes "다" at the limit, then ㄴ makes "단", then ㅏ moves
        // ㄴ on ("다나"), which is over: the cap waits for the composition before it cuts.
        val h = Harness(committed("가나"), compareSelection = false)
        var owner = committed("가나")
        listOf(composing("가나ㄷ", 2), composing("가나다", 2), composing("가나단", 2)).forEach {
            h.editor = it
            h.reconcile(owner)
            owner = committed(h.reports.last().text.take(3))
            h.reconcile(owner)
        }
        h.editor = TextFieldValue("가나다나", TextRange(4), composition = TextRange(3, 4))
        assertEquals(Outcome.Reported, h.reconcile(owner))
        owner = committed("가나다")
        assertEquals(Outcome.Deferred, h.reconcile(owner))
        assertEquals(emptyList(), h.writes)
        h.editor = committed("가나다나")
        assertEquals(Outcome.Pushed, h.reconcile(owner))
        assertEquals("가나다", h.editor.text)
    }
}
