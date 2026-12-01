package build.raft.app.thread

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The composer's dictation-end snapshot (#wg-live:#47): taken when dictation ends, diffed only by an
 * actual send, once; never by an unsent or abandoned draft.
 */
class ThreadVoiceDictationDictionarySnapshotTest {
    @Test
    fun theSnapshotIsTheTextWhenDictationEndedAndOneSendTakesIt() {
        val snapshot = ThreadVoiceDictationDictionarySnapshot()
        snapshot.onDictationBusyChanged(busy = true, composerText = "")
        snapshot.onDictationBusyChanged(busy = false, composerText = "review the scope db schema")
        assertEquals("review the scope db schema", snapshot.takeForSend())
        assertNull(snapshot.takeForSend(), "a second send has nothing to diff")
    }

    @Test
    fun clearingTheComposerOrSendingMidDictationLearnsNothing() {
        val abandoned = ThreadVoiceDictationDictionarySnapshot()
        abandoned.onDictationBusyChanged(busy = true, composerText = "")
        abandoned.onDictationBusyChanged(busy = false, composerText = "scope db")
        abandoned.onComposerBlank()
        assertNull(abandoned.takeForSend())

        val midDictation = ThreadVoiceDictationDictionarySnapshot()
        midDictation.onDictationBusyChanged(busy = true, composerText = "")
        midDictation.onDictationBusyChanged(busy = false, composerText = "first take")
        midDictation.onDictationBusyChanged(busy = true, composerText = "first take")
        assertNull(midDictation.takeForSend(), "Send during a dictation: its end, not the send, is the snapshot")
    }

    @Test
    fun withoutADictationThereIsNoSnapshot() {
        val snapshot = ThreadVoiceDictationDictionarySnapshot()
        snapshot.onDictationBusyChanged(busy = false, composerText = "typed by hand")
        assertNull(snapshot.takeForSend())
    }
}
