package build.raft.app

import androidx.compose.ui.unit.dp
import build.raft.app.data.AGENT_STATUS_CHIPS_V0_FEATURE_FLAG_KEY
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.thread.LazyViewportAnchorFallback
import build.raft.app.thread.LazyViewportAnchorPlacement
import build.raft.app.thread.LazyViewportAnchorTarget
import build.raft.app.thread.LazyViewportIntent
import build.raft.app.thread.ThreadAgentStatusRowHeight
import build.raft.app.thread.ThreadAgentStatusWorkingStep
import build.raft.app.thread.ThreadBottomClearanceViewportAction
import build.raft.app.thread.ThreadBottomLine
import build.raft.app.thread.ThreadBottomScrollPaddingListItemKey
import build.raft.app.thread.ThreadListEndLine
import build.raft.app.thread.resolveThreadBottomClearanceViewportAction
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
    fun optionABottomClearanceReservesOnlyStatusRowAndNeverMentionCard() {
        // Idle (no status line, no mention card): strictly 16dp whether chips flag is ON or OFF.
        val idleOn = threadListEndLine(chipsEnabled = true, lineShown = false, lineHeight = ThreadAgentStatusRowHeight)
        val idleOff = threadListEndLine(chipsEnabled = false, lineShown = false, lineHeight = 24.dp)
        assertEquals(ThreadListEndLine(shown = false, height = 0.dp), idleOn)
        assertEquals(ThreadListEndLine(shown = false, height = 0.dp), idleOff)
        assertEquals(16.dp, threadBottomSpacerAndAnchorTrailingHeight(idleOn.shown, idleOn.height))
        assertEquals(16.dp, threadBottomSpacerAndAnchorTrailingHeight(idleOff.shown, idleOff.height))

        // Active StatusChips (32dp): 16 + 32 + 6 = 54dp.
        val activeChips = threadListEndLine(chipsEnabled = true, lineShown = true, lineHeight = ThreadAgentStatusRowHeight)
        assertEquals(ThreadListEndLine(shown = true, height = ThreadAgentStatusRowHeight), activeChips)
        assertEquals(54.dp, threadBottomSpacerAndAnchorTrailingHeight(activeChips.shown, activeChips.height))

        // Active TypingLine / WorkerLine (24dp, flag-off or flag-on): 16 + 24 + 6 = 46dp.
        val activeTyping = threadListEndLine(chipsEnabled = false, lineShown = true, lineHeight = 24.dp)
        assertEquals(ThreadListEndLine(shown = true, height = 24.dp), activeTyping)
        assertEquals(46.dp, threadBottomSpacerAndAnchorTrailingHeight(activeTyping.shown, activeTyping.height))

        // ExternalMentionCard alone (56dp) with or without dock top padding: pure float, adds 0.dp list clearance.
        val mentionAlone =
            threadListEndLine(
                chipsEnabled = true,
                lineShown = false,
                lineHeight = 0.dp,
                mentionCardHeight = 56.dp,
                dockTopPadding = 8.dp,
            )
        assertEquals(ThreadListEndLine(shown = false, height = 0.dp), mentionAlone)
        assertEquals(16.dp, threadBottomSpacerAndAnchorTrailingHeight(mentionAlone.shown, mentionAlone.height))

        val mentionNoDock =
            threadListEndLine(
                chipsEnabled = true,
                lineShown = false,
                lineHeight = 0.dp,
                mentionCardHeight = 56.dp,
                dockTopPadding = 0.dp,
            )
        assertEquals(ThreadListEndLine(shown = false, height = 0.dp), mentionNoDock)
        assertEquals(16.dp, threadBottomSpacerAndAnchorTrailingHeight(mentionNoDock.shown, mentionNoDock.height))

        // Active StatusChips (32dp) + ExternalMentionCard (56dp): reserves ONLY statusHeight (32dp), never adds card height.
        val statusWithMention =
            threadListEndLine(
                chipsEnabled = true,
                lineShown = true,
                lineHeight = ThreadAgentStatusRowHeight,
                mentionCardHeight = 56.dp,
                dockTopPadding = 8.dp,
            )
        assertEquals(ThreadListEndLine(shown = true, height = ThreadAgentStatusRowHeight), statusWithMention)
        assertEquals(54.dp, threadBottomSpacerAndAnchorTrailingHeight(statusWithMention.shown, statusWithMention.height))
    }

    @Test
    fun floatStackJumpControlsInsetClearsTallerOfStatusRowOrMentionCardWithoutSumming() {
        val stack = ThreadComposerFloatStack().apply { dockTopPadding = 8.dp }
        assertEquals(0.dp, stack.jumpControlsBottomInset)

        // Status row alone (32dp row + 8dp dock top padding = 40dp above composer -> 32dp above list).
        stack.occupiedAboveComposer = 40.dp
        assertEquals(32.dp, stack.jumpControlsBottomInset)

        // Mention card (56dp) directly above composer (6 + 56 - 8 = 54dp above list) takes maxOf(32, 54) = 54dp (NOT 86dp).
        stack.mentionCardHeight = 56.dp
        assertEquals(54.dp, stack.jumpControlsBottomInset)

        // Status row hidden underneath (occupiedAboveComposer = 0dp): still 54dp.
        stack.occupiedAboveComposer = 0.dp
        assertEquals(54.dp, stack.jumpControlsBottomInset)

        // Hypothetical taller status row (80dp above composer -> 72dp above list) wins over shorter mention card.
        stack.occupiedAboveComposer = 80.dp
        assertEquals(72.dp, stack.jumpControlsBottomInset)

        // Mention card dismissed: returns to status row clearance.
        stack.mentionCardHeight = 0.dp
        stack.occupiedAboveComposer = 40.dp
        assertEquals(32.dp, stack.jumpControlsBottomInset)
    }

    @Test
    fun bottomClearanceViewportActionKeepsHistoryStationaryAndFollowsOnlyAtEnd() {
        val anchored =
            LazyViewportIntent.Anchored(
                target = LazyViewportAnchorTarget.Message("m40"),
                offset = 0,
                layoutGeneration = 0L,
                placement = LazyViewportAnchorPlacement.Focused,
                fallback = LazyViewportAnchorFallback.Free,
            )

        fun resolve(
            reverseLayout: Boolean = true,
            prevShown: Boolean = true,
            nextShown: Boolean = true,
            prevPx: Int = 54,
            nextPx: Int = 116,
            intent: LazyViewportIntent = anchored,
            rawFirstIndex: Int = 0,
            rawFirstOffset: Int = 0,
            rawFirstKey: Any? = ThreadBottomScrollPaddingListItemKey,
            listEndInView: Boolean = true,
            restsOnListEnd: Boolean = false,
            scrollInProgress: Boolean = false,
            placementSettled: Boolean = true,
            newerPagePending: Boolean = false,
        ) =
            resolveThreadBottomClearanceViewportAction(
                reverseLayout = reverseLayout,
                prevOverlayShown = prevShown,
                nextOverlayShown = nextShown,
                prevSpacerHeightPx = prevPx,
                nextSpacerHeightPx = nextPx,
                intent = intent,
                rawFirstVisibleItemIndex = rawFirstIndex,
                rawFirstVisibleItemScrollOffset = rawFirstOffset,
                rawFirstVisibleItemKey = rawFirstKey,
                listEndInView = listEndInView,
                restsOnListEnd = restsOnListEnd,
                scrollInProgress = scrollInProgress,
                placementSettled = placementSettled,
                newerPagePending = newerPagePending,
            )

        // FollowingLatest rides natively in one frame.
        assertEquals(ThreadBottomClearanceViewportAction.None, resolve(intent = LazyViewportIntent.FollowingLatest))
        // Scrolled deep into history (rawFirstIndex > 0): 0 px movement natively.
        assertEquals(
            ThreadBottomClearanceViewportAction.None,
            resolve(rawFirstIndex = 2, rawFirstOffset = 30, rawFirstKey = "m68", listEndInView = false),
        )
        // Parked at bottom under Anchored intent: retire to FollowingLatest when growing or shrinking.
        assertEquals(
            ThreadBottomClearanceViewportAction.FollowLatest,
            resolve(prevShown = false, nextShown = true, prevPx = 16, nextPx = 54, restsOnListEnd = true),
        )
        assertEquals(
            ThreadBottomClearanceViewportAction.FollowLatest,
            resolve(prevShown = true, nextShown = false, prevPx = 54, nextPx = 16, restsOnListEnd = true),
        )
        // Overlapping bottom spacer (rawFirstIndex == 0 && rawFirstOffset > 0, !restsOnListEnd):
        // growing from an already-active overlay compensates offset by +deltaPx (0 px movement).
        assertEquals(
            ThreadBottomClearanceViewportAction.CompensateRawOffset(102),
            resolve(prevShown = true, nextShown = true, prevPx = 54, nextPx = 116, rawFirstOffset = 40),
        )
        // Shrinking partially compensates offset by -|deltaPx| (0 px movement).
        assertEquals(
            ThreadBottomClearanceViewportAction.CompensateRawOffset(20),
            resolve(prevShown = true, nextShown = true, prevPx = 116, nextPx = 76, rawFirstOffset = 60),
        )
        // Shrinking past 0 clamps cleanly to 0 instead of letting item 0 get evicted.
        assertEquals(
            ThreadBottomClearanceViewportAction.CompensateRawOffset(0),
            resolve(prevShown = true, nextShown = false, prevPx = 116, nextPx = 16, rawFirstOffset = 40),
        )
        // Zero height change (e.g. working agent count changes while chip row stays 32dp): no-op.
        assertEquals(ThreadBottomClearanceViewportAction.None, resolve(prevPx = 54, nextPx = 54, rawFirstOffset = 40))
        // Forward layout, dragging, or unsettled placement: no-op.
        assertEquals(ThreadBottomClearanceViewportAction.None, resolve(reverseLayout = false, rawFirstOffset = 40))
        assertEquals(ThreadBottomClearanceViewportAction.None, resolve(scrollInProgress = true, rawFirstOffset = 40))
        assertEquals(ThreadBottomClearanceViewportAction.None, resolve(intent = LazyViewportIntent.UserDragging, rawFirstOffset = 40))
        assertEquals(ThreadBottomClearanceViewportAction.None, resolve(placementSettled = false, rawFirstOffset = 40))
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
