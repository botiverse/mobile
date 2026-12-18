package build.raft.app

import build.raft.app.data.AgentActivityRecentStep
import build.raft.app.data.AgentActivityTurn
import build.raft.app.data.AgentActivityTurnOutcome
import build.raft.app.members.MembersActivityOverviewDurationParts
import build.raft.app.members.MembersActivityOverviewNewTurnAction
import build.raft.app.members.MembersActivityOverviewNewestItems
import build.raft.app.members.MembersAgentNowRow
import build.raft.app.members.isMembersAgentStepPath
import build.raft.app.members.membersActivityOverviewClockRange
import build.raft.app.members.membersActivityOverviewDurationParts
import build.raft.app.members.membersActivityOverviewNewTurnAction
import build.raft.app.members.membersActivityOverviewNewestItems
import build.raft.app.members.membersAgentNowRows
import build.raft.app.members.membersAgentStartEllipsized
import build.raft.app.members.normalizeMembersAgentStepSingleLine
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat12Hour
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Web AgentActivityOverview helpers (formatTurnDuration, formatClockRange, overviewNewestItems). */
class MembersAgentActivityOverviewFormatTest {
    // 2026-06-19, UTC+8 (the visual fixture day).
    private val context = RaftTimeContext(localOffsetMinutes = 480, todayEpochDay = 20623L)
    private val t1200 = 1781870400000L // 2026-06-19T12:00:00Z = 20:00 local

    @Test
    fun durationRoundsToSecondsWithAOneSecondFloor() {
        assertEquals(MembersActivityOverviewDurationParts(0, 0, 1), membersActivityOverviewDurationParts(0))
        assertEquals(MembersActivityOverviewDurationParts(0, 0, 41), membersActivityOverviewDurationParts(40_600))
        assertEquals(MembersActivityOverviewDurationParts(0, 1, 41), membersActivityOverviewDurationParts(101_000))
        assertEquals(MembersActivityOverviewDurationParts(2, 5, 0), membersActivityOverviewDurationParts(7_500_000))
    }

    @Test
    fun clockRangeWritesASharedMinuteOrDayPeriodOnce() {
        assertEquals("20:00" to null, membersActivityOverviewClockRange(t1200, t1200 + 20_000, context))
        assertEquals("20:00" to "20:01", membersActivityOverviewClockRange(t1200, t1200 + 101_000, context))
        val twelve = context.copy(timeFormat = RaftTimeFormat12Hour)
        assertEquals("08:00" to "08:06 PM", membersActivityOverviewClockRange(t1200, t1200 + 360_000, twelve))
        // A turn on an earlier day carries its date; the end drops it when the turn stayed on that day.
        val dayBefore = t1200 - 86_400_000L
        assertEquals("06-18 20:00" to "20:06", membersActivityOverviewClockRange(dayBefore, dayBefore + 360_000, context))
    }

    @Test
    fun aNewTurnFollowsTheBottomOnlyForAReaderParkedThere() {
        // First placement always lands at the bottom (web: first load scrolls to the newest).
        assertEquals(MembersActivityOverviewNewTurnAction.FollowBottom, membersActivityOverviewNewTurnAction(placed = false, followingBottom = false, scrolling = true))
        assertEquals(MembersActivityOverviewNewTurnAction.FollowBottom, membersActivityOverviewNewTurnAction(placed = true, followingBottom = true, scrolling = false))
        // A drag in progress or a reader who left the tail is never moved: the hint shows instead.
        assertEquals(MembersActivityOverviewNewTurnAction.ShowHint, membersActivityOverviewNewTurnAction(placed = true, followingBottom = true, scrolling = true))
        assertEquals(MembersActivityOverviewNewTurnAction.ShowHint, membersActivityOverviewNewTurnAction(placed = true, followingBottom = false, scrolling = false))
    }

    @Test
    fun nowRowsFillUpToThreeWithRunningStepsThenFinishedTurnsAndKeepIdleUnchanged() {
        fun turn(id: String, at: Long) = AgentActivityTurn(
            id = id,
            startedAtEpochMillis = at,
            endedAtEpochMillis = at + 1_000L,
            outcome = AgentActivityTurnOutcome.Completed,
            trigger = null,
            actions = emptyList(),
            toolCalls = 1,
            problems = emptyList(),
            problemCount = 0,
            messagesSent = 0,
            lastReplyMessageId = null,
        )
        fun step(n: Int) = AgentActivityRecentStep(
            id = "row-$n:0",
            title = "Running command",
            detail = "step $n",
            startedAtEpochMillis = t1200 + n * 1_000L,
        )
        val finished = listOf(turn("t1", t1200 - 10_000), turn("t2", t1200 - 20_000), turn("t3", t1200 - 30_000), turn("t4", t1200 - 40_000))
        fun running(vararg steps: AgentActivityRecentStep) =
            turn("run", t1200).copy(running = true, outcome = AgentActivityTurnOutcome.Unknown, recentSteps = steps.toList())

        // Running with 0 steps: top 3 finished turns (unchanged from prior behavior).
        assertEquals(
            listOf("turn:t1", "turn:t2", "turn:t3"),
            membersAgentNowRows(finished, running()).map { rowKey(it) },
        )
        // Running with 1 step: 1 step + 2 newest finished turns.
        assertEquals(
            listOf("step:row-1:0", "turn:t1", "turn:t2"),
            membersAgentNowRows(finished, running(step(1))).map { rowKey(it) },
        )
        // Running with 2 steps: 2 steps (newest first) + 1 newest finished turn.
        assertEquals(
            listOf("step:row-2:0", "step:row-1:0", "turn:t1"),
            membersAgentNowRows(finished, running(step(2), step(1))).map { rowKey(it) },
        )
        // Running with 5 steps: capped strictly at 3 newest steps, 0 turns.
        assertEquals(
            listOf("step:row-5:0", "step:row-4:0", "step:row-3:0"),
            membersAgentNowRows(finished, running(step(5), step(4), step(3), step(2), step(1))).map { rowKey(it) },
        )
        // Idle: skips finished[0] (in focus line) and takes the next 3 finished turns.
        assertEquals(
            listOf("turn:t2", "turn:t3", "turn:t4"),
            membersAgentNowRows(finished, running = null).map { rowKey(it) },
        )
        // Limit 0 (Activity overview header): empty.
        assertEquals(emptyList(), membersAgentNowRows(finished, running(step(1)), limit = 0))
    }

    @Test
    fun stepPathDetectionAndStartEllipsisPreserveTailAndSurrogates() {
        assertTrue(isMembersAgentStepPath("packages/server/src/routes/agents.ts"))
        assertTrue(isMembersAgentStepPath("src/a.ts"))
        assertTrue(isMembersAgentStepPath("/tmp/out.log"))
        assertFalse(isMembersAgentStepPath("pnpm --filter @botiverse/raft-server test"))
        assertFalse(isMembersAgentStepPath("src/my file.ts"))
        assertFalse(isMembersAgentStepPath("agents.ts"))
        assertFalse(isMembersAgentStepPath("git status\ngit diff"))

        // Fits untouched when width allows.
        assertEquals("src/a.ts", membersAgentStartEllipsized("src/a.ts") { it.length <= 20 })
        // Long path keeps filename tail behind leading ellipsis.
        val path = "packages/server/src/routes/agents.ts"
        val cut = membersAgentStartEllipsized(path) { it.length <= 20 }
        assertTrue(cut.startsWith("…"), "expected leading ellipsis: $cut")
        assertTrue(cut.endsWith("routes/agents.ts"), "expected filename tail preserved: $cut")
        assertEquals(20, cut.length)

        // Never splits a UTF-16 surrogate pair when cutting from the start.
        val emojiPath = "dir/\uD83E\uDDA6/agents.ts"
        val cutAtEmoji = membersAgentStartEllipsized(emojiPath) { it.length <= 12 }
        assertTrue(cutAtEmoji.startsWith("…"))
        assertFalse(cutAtEmoji[1].isLowSurrogate(), "must not start tail with orphan low surrogate: $cutAtEmoji")

        assertEquals("echo hi echo bye", normalizeMembersAgentStepSingleLine("  echo hi\n\techo bye  "))
    }

    private fun rowKey(row: MembersAgentNowRow): String =
        when (row) {
            is MembersAgentNowRow.Step -> "step:${row.step.id}"
            is MembersAgentNowRow.Turn -> "turn:${row.turn.id}"
        }

    @Test
    fun newestItemsFoldOlderItemsAboveAndIncludeUnlistedPastFiftyCap() {
        val twelve = (1..12).map { "m$it" }
        assertEquals(
            MembersActivityOverviewNewestItems(earlier = 9, visible = listOf("m10", "m11", "m12"), inRawLog = 0),
            membersActivityOverviewNewestItems(twelve, shown = 3, expanded = false),
        )
        assertEquals(
            MembersActivityOverviewNewestItems(earlier = 0, visible = twelve, inRawLog = 0),
            membersActivityOverviewNewestItems(twelve, shown = 3, expanded = true),
        )
        // A running turn gaining a new item keeps the newest 3 in view without growing height.
        val thirteen = twelve + "m13"
        assertEquals(
            MembersActivityOverviewNewestItems(earlier = 10, visible = listOf("m11", "m12", "m13"), inRawLog = 0),
            membersActivityOverviewNewestItems(thirteen, shown = 3, expanded = false),
        )
        // At or under the shown threshold: all visible, nothing folded.
        assertEquals(
            MembersActivityOverviewNewestItems(earlier = 0, visible = listOf("a", "b", "c"), inRawLog = 0),
            membersActivityOverviewNewestItems(listOf("a", "b", "c"), shown = 3, expanded = false),
        )
        assertEquals(
            MembersActivityOverviewNewestItems(earlier = 0, visible = emptyList<String>(), inRawLog = 0),
            membersActivityOverviewNewestItems(emptyList(), shown = 3, expanded = false),
        )
        // Past the server's 50-item cap: collapsed fold counts unlisted older items too; expanded moves them to inRawLog.
        val fiftySent = (6..55).map { "m$it" }
        assertEquals(
            MembersActivityOverviewNewestItems(earlier = 52, visible = listOf("m53", "m54", "m55"), inRawLog = 0),
            membersActivityOverviewNewestItems(fiftySent, shown = 3, expanded = false, total = 55),
        )
        assertEquals(
            MembersActivityOverviewNewestItems(earlier = 0, visible = fiftySent, inRawLog = 5),
            membersActivityOverviewNewestItems(fiftySent, shown = 3, expanded = true, total = 55),
        )
        val fiftyEvents = (8..57).map { "e$it" }
        assertEquals(
            MembersActivityOverviewNewestItems(earlier = 52, visible = listOf("e53", "e54", "e55", "e56", "e57"), inRawLog = 0),
            membersActivityOverviewNewestItems(fiftyEvents, shown = 5, expanded = false, total = 57),
        )
        assertEquals(
            MembersActivityOverviewNewestItems(earlier = 0, visible = fiftyEvents, inRawLog = 7),
            membersActivityOverviewNewestItems(fiftyEvents, shown = 5, expanded = true, total = 57),
        )
    }
}
