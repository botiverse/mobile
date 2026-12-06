package build.raft.app.thread

import build.raft.app.data.VoiceDictationDictionaryTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The composer's dictation-end snapshot (#wg-live:#47): taken when dictation ends, with the
 * conversation it ended in; diffed only by an actual send to that conversation, once; never by an
 * unsent or abandoned draft, or by a send after the composer moved to another conversation.
 */
class ThreadVoiceDictationDictionarySnapshotTest {
    private val channelA = VoiceDictationDictionaryTarget("s1", "ch-a", null)
    private val channelB = VoiceDictationDictionaryTarget("s1", "ch-b", null)
    private val threadA = VoiceDictationDictionaryTarget("s1", "ch-a", "t1")

    private fun dictatedOn(target: VoiceDictationDictionaryTarget?, text: String): ThreadVoiceDictationDictionarySnapshot =
        ThreadVoiceDictationDictionarySnapshot().apply {
            onDictationBusyChanged(busy = true, composerText = "", target = target)
            onDictationBusyChanged(busy = false, composerText = text, target = target)
        }

    @Test
    fun theSnapshotIsTheTextWhenDictationEndedAndOneSendTakesIt() {
        val snapshot = dictatedOn(channelA, "review the scope db schema")
        assertEquals("review the scope db schema", snapshot.takeForSend(channelA))
        assertNull(snapshot.takeForSend(channelA), "a second send has nothing to diff")
    }

    @Test
    fun clearingTheComposerOrSendingMidDictationLearnsNothing() {
        val abandoned = dictatedOn(channelA, "scope db")
        abandoned.onComposerBlank()
        assertNull(abandoned.takeForSend(channelA))

        val midDictation = dictatedOn(channelA, "first take")
        midDictation.onDictationBusyChanged(busy = true, composerText = "first take", target = channelA)
        assertNull(midDictation.takeForSend(channelA), "Send during a dictation: its end, not the send, is the snapshot")
    }

    @Test
    fun withoutADictationThereIsNoSnapshot() {
        val snapshot = ThreadVoiceDictationDictionarySnapshot()
        snapshot.onDictationBusyChanged(busy = false, composerText = "typed by hand", target = channelA)
        assertNull(snapshot.takeForSend(channelA))
    }

    @Test
    fun aSendToAnotherConversationThanTheDictationsLearnsNothingAndDropsIt() {
        val snapshot = dictatedOn(channelA, "scope db")
        assertNull(snapshot.takeForSend(channelB))
        assertNull(snapshot.takeForSend(channelA), "the mismatched send dropped it")
        assertNull(dictatedOn(channelA, "scope db").takeForSend(threadA), "a thread is another conversation")
        assertNull(dictatedOn(null, "scope db").takeForSend(null), "no server: nothing to learn for")
    }

    @Test
    fun switchingTheComposerToAnotherConversationDropsTheSnapshot() {
        val switched = dictatedOn(channelA, "scope db")
        switched.onTargetChanged(channelB)
        switched.onTargetChanged(channelA)
        assertNull(switched.takeForSend(channelA), "switching back does not bring it back")

        val stayed = dictatedOn(channelA, "scope db")
        stayed.onTargetChanged(channelA)
        assertEquals("scope db", stayed.takeForSend(channelA))
    }

    @Test
    fun switchingConversationMidDictationSnapshotsNeitherDraft() {
        val snapshot = ThreadVoiceDictationDictionarySnapshot()
        snapshot.onDictationBusyChanged(busy = true, composerText = "", target = channelA)
        snapshot.onTargetChanged(channelB)
        // The aborted dictation goes idle while the composer shows B's typed draft.
        snapshot.onDictationBusyChanged(busy = false, composerText = "typed in b", target = channelB)
        assertNull(snapshot.takeForSend(channelB), "B's draft was never dictated")

        val back = ThreadVoiceDictationDictionarySnapshot()
        back.onDictationBusyChanged(busy = true, composerText = "", target = channelA)
        back.onTargetChanged(channelB)
        back.onTargetChanged(channelA)
        back.onDictationBusyChanged(busy = false, composerText = "a draft", target = channelA)
        assertNull(back.takeForSend(channelA), "switching back mid-dictation does not make its end a snapshot")

        // The next dictation, started and ended in B, is a snapshot again.
        snapshot.onDictationBusyChanged(busy = true, composerText = "typed in b", target = channelB)
        snapshot.onDictationBusyChanged(busy = false, composerText = "scope db", target = channelB)
        assertEquals("scope db", snapshot.takeForSend(channelB))
    }

    @Test
    fun hasDictatedTracksWhetherBlankComposerWatcherIsNeeded() {
        val snapshot = ThreadVoiceDictationDictionarySnapshot()
        kotlin.test.assertFalse(snapshot.hasDictated)
        snapshot.onDictationBusyChanged(busy = true, composerText = "", target = channelA)
        kotlin.test.assertFalse(snapshot.hasDictated)
        snapshot.onDictationBusyChanged(busy = false, composerText = "scope db", target = channelA)
        kotlin.test.assertTrue(snapshot.hasDictated)

        snapshot.onComposerBlank()
        kotlin.test.assertFalse(snapshot.hasDictated)

        val taken = dictatedOn(channelA, "scope db")
        kotlin.test.assertTrue(taken.hasDictated)
        assertEquals("scope db", taken.takeForSend(channelA))
        kotlin.test.assertFalse(taken.hasDictated)

        val switched = dictatedOn(channelA, "scope db")
        kotlin.test.assertTrue(switched.hasDictated)
        switched.onTargetChanged(channelB)
        kotlin.test.assertFalse(switched.hasDictated)
    }
}

/** Where the one-time learning notice ranks among the composer's voice banners (web, Kate/Kirby 12-02). */
class ThreadVoiceDictationDictionaryNoticePriorityTest {
    private fun visible(
        hasNotice: Boolean = true,
        flagOn: Boolean = true,
        learningOn: Boolean = true,
        canShowSurface: Boolean = true,
        hasError: Boolean = false,
        fallbackActive: Boolean = false,
        showLowQuota: Boolean = false,
    ) = voiceDictationDictionaryNoticeVisible(hasNotice, flagOn, learningOn, canShowSurface, hasError, fallbackActive, showLowQuota)

    @Test
    fun errorsFallbackAndLowQuotaRankAboveTheNotice() {
        kotlin.test.assertTrue(visible())
        kotlin.test.assertFalse(visible(hasError = true))
        kotlin.test.assertFalse(visible(fallbackActive = true))
        kotlin.test.assertFalse(visible(showLowQuota = true))
    }

    @Test
    fun itNeedsANoticeTheFlagLearningAndAComposerThatShowsVoice() {
        kotlin.test.assertFalse(visible(hasNotice = false))
        kotlin.test.assertFalse(visible(flagOn = false))
        kotlin.test.assertFalse(visible(learningOn = false))
        kotlin.test.assertFalse(visible(canShowSurface = false))
    }
}
