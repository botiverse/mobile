package build.raft.app

import androidx.compose.ui.unit.dp
import build.raft.app.data.AGENT_STATUS_CHIPS_V0_FEATURE_FLAG_KEY
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.thread.ThreadAgentStatusRowHeight
import build.raft.app.thread.ThreadAgentStatusWorkingStep
import build.raft.app.thread.ThreadBottomLine
import build.raft.app.thread.ThreadListEndLine
import build.raft.app.thread.threadListEndLine
import build.raft.app.thread.threadAgentStatusSentenceLabel
import build.raft.app.thread.threadAgentStatusWorkingStep
import build.raft.app.thread.threadBottomLine
import build.raft.app.thread.threadBottomSpacerAndAnchorTrailingHeight
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Agent status chips above the composer (#proj-mobile:#640, `agent_status_chips_v0`). */
class ThreadAgentStatusRowTest {
    @Test
    fun flagIsAskedForAndOffUnlessTheServerTurnsItOn() {
        assertEquals("agent_status_chips_v0", AGENT_STATUS_CHIPS_V0_FEATURE_FLAG_KEY)
        assertTrue(AGENT_STATUS_CHIPS_V0_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(AGENT_STATUS_CHIPS_V0_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
    }

    @Test
    fun flagOffKeepsEveryTextLine() {
        fun line(failed: Boolean, typing: Boolean, channel: Boolean, worker: Boolean) =
            threadBottomLine(chipsEnabled = false, hasFailedTurns = failed, hasTyping = typing, channelWorking = channel, hasWorkerLine = worker)
        assertEquals(ThreadBottomLine.FailedTurnLine, line(failed = true, typing = true, channel = true, worker = true))
        assertEquals(ThreadBottomLine.TypingLine, line(failed = false, typing = true, channel = true, worker = true))
        assertEquals(ThreadBottomLine.TypingLine, line(failed = false, typing = true, channel = false, worker = false))
        assertEquals(ThreadBottomLine.WorkerLine, line(failed = false, typing = false, channel = false, worker = true))
        assertEquals(ThreadBottomLine.None, line(failed = false, typing = false, channel = false, worker = false))
    }

    @Test
    fun flagOnMakesFailuresAndChannelWorkingChipsButKeepsDmTypingText() {
        fun line(failed: Boolean, typing: Boolean, channel: Boolean, worker: Boolean) =
            threadBottomLine(chipsEnabled = true, hasFailedTurns = failed, hasTyping = typing, channelWorking = channel, hasWorkerLine = worker)
        assertEquals(ThreadBottomLine.StatusChips, line(failed = true, typing = false, channel = false, worker = true))
        assertEquals(ThreadBottomLine.StatusChips, line(failed = false, typing = true, channel = true, worker = false))
        // Who is typing in a DM or a thread, with no failure: still the text line.
        assertEquals(ThreadBottomLine.TypingLine, line(failed = false, typing = true, channel = false, worker = false))
        assertEquals(ThreadBottomLine.WorkerLine, line(failed = false, typing = false, channel = false, worker = true))
    }

    @Test
    fun withChipsTheListEndKeepsOneFixedRowSlotWhateverShows() {
        // Chips float: the same slot with nothing, a text line or the chips above the composer.
        val slots =
            listOf(false to 24.dp, true to 24.dp, true to ThreadAgentStatusRowHeight).map { (shown, height) ->
                val line = threadListEndLine(chipsEnabled = true, lineShown = shown, lineHeight = height)
                threadBottomSpacerAndAnchorTrailingHeight(line.shown, line.height)
            }
        assertEquals(setOf(16.dp + ThreadAgentStatusRowHeight + 6.dp), slots.toSet())
        // Off: the end grows only while a line shows, as before.
        assertEquals(ThreadListEndLine(false, 24.dp), threadListEndLine(chipsEnabled = false, lineShown = false, lineHeight = 24.dp))
        assertEquals(ThreadListEndLine(true, 24.dp), threadListEndLine(chipsEnabled = false, lineShown = true, lineHeight = 24.dp))
    }

    @Test
    fun workingChipStepsDownBesideAFailure() {
        // Alone: the full sentence, whatever the room.
        assertEquals(ThreadAgentStatusWorkingStep.Full, threadAgentStatusWorkingStep(available = 100, failure = null, gap = 6, short = 500))
        // Beside a failure: the short summary when both fit, exactly or with room to spare.
        assertEquals(ThreadAgentStatusWorkingStep.Short, threadAgentStatusWorkingStep(available = 360, failure = 200, gap = 6, short = 154))
        // One pixel short: faces + count, and the failure's label ellipsizes instead.
        assertEquals(ThreadAgentStatusWorkingStep.Count, threadAgentStatusWorkingStep(available = 360, failure = 200, gap = 6, short = 155))
        assertEquals(ThreadAgentStatusWorkingStep.Count, threadAgentStatusWorkingStep(available = 360, failure = 900, gap = 6, short = 60))
    }

    @Test
    fun oneAgentLabelDropsTheClosingStopOnly() {
        assertEquals("Niko couldn't reply: its usage is used up", threadAgentStatusSentenceLabel("Niko couldn't reply: its usage is used up."))
        assertEquals("Niko 没能回复：用量已用完", threadAgentStatusSentenceLabel("Niko 没能回复：用量已用完。"))
        assertEquals("Retry at 3.5", threadAgentStatusSentenceLabel("Retry at 3.5"))
    }
}
