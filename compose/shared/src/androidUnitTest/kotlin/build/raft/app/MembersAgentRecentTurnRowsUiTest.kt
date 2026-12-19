package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentActivityActionCount
import build.raft.app.data.AgentActivityActionKind
import build.raft.app.data.AgentActivityOverviewState
import build.raft.app.data.AgentActivityOverviewStatus
import build.raft.app.data.AgentActivityRecentStep
import build.raft.app.data.AgentActivityTurn
import build.raft.app.data.AgentActivityTurnOutcome
import build.raft.app.data.AgentActivityTurnTrigger
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftTimeZoneRuntime
import build.raft.app.data.SentMessagePlace
import build.raft.app.data.SentMessagePreview
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentActivityOverviewBinding
import build.raft.app.members.MembersAgentNowRow
import build.raft.app.members.MembersAgentNowRows
import build.raft.app.members.MembersAgentNowSentTag
import build.raft.app.members.MembersAgentRecentActivityCard
import build.raft.app.members.MembersAgentRecentStepDetailTag
import build.raft.app.members.MembersAgentRecentStepPathTag
import build.raft.app.members.MembersAgentRecentStepTitleTag
import build.raft.app.members.MembersAgentRecentTurnBadgesTag
import build.raft.app.members.MembersAgentRecentTurnRows
import build.raft.app.members.MembersAgentRecentTurnTextTag
import build.raft.app.members.MembersAgentRecentTurnTimeTag
import build.raft.app.members.profilev2.AgentProfileV2NowCard
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat12Hour
import build.raft.app.model.RaftTimeFormat24Hour
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.designsystem.components.RaftStepStatus
import build.raft.designsystem.text.RaftText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Recent activity rows' layout and formatting on a real composition ([MembersAgentRecentTurnRows]):
 * - Shared time column across days ("00:18" above "Jun 18, 23:57"): every row's text starts at the
 *   same x, right of the widest time label, and no label is cut or wrapped.
 * - Web-aligned short date-time format on earlier days ("Nov 21, 11:23" / "11月21日 11:23"), clock
 *   only on today, respecting account `preferredTimezone` and per-instant DST offsets (#251).
 * - Compact finished-turn rows (`slock#19515` + `#19525`): omit `"No message sent"` badge, show
 *   sent-message plain-text previews (`#channel · words`, `DM · words`, Lounge title, or bare words),
 *   fall back to single-line actions when no readable preview exists, and keep error badges inline.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1500dp")
class MembersAgentRecentTurnRowsUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun remember() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        RaftTimeZoneRuntime.resetForTest()
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
        RaftTimeZoneRuntime.resetForTest()
    }

    private fun ComposeUiTest.rows(
        turns: List<AgentActivityTurn>,
        timeContext: RaftTimeContext,
        fontScale: Float = 1f,
    ) {
        setContent {
            MigrationFixtureHost {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    // The card's inner width on a 390dp phone.
                    Box(Modifier.width(318.dp)) {
                        MembersAgentRecentTurnRows(
                            rows = turns,
                            timeContext = timeContext,
                        )
                    }
                }
            }
        }
    }

    private fun ComposeUiTest.rows(case: AgentRecentActivityCase, fontScale: Float = 1f, timeFormat: String? = null) {
        rows(
            turns = case.finished,
            timeContext = timeFormat?.let { case.timeContext.copy(timeFormat = it) } ?: case.timeContext,
            fontScale = fontScale,
        )
    }

    private fun ComposeUiTest.bounds(tag: String): List<Rect> =
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }

    private fun ComposeUiTest.assertOneTextColumn() {
        val times = bounds(MembersAgentRecentTurnTimeTag)
        val texts = bounds(MembersAgentRecentTurnTextTag)
        assertEquals(3, times.size, "times=$times")
        assertEquals(3, texts.size, "texts=$texts")
        // The labels differ in width (one has no date), and all start at the column's left.
        assertTrue(times.map { it.width }.distinct().size > 1, "the labels should differ in width: $times")
        assertEquals(1, times.map { it.left }.distinct().size, "times=$times")
        // Every text starts at one x, right of the widest label, and ends at the rows' right edge.
        assertEquals(1, texts.map { it.left }.distinct().size, "texts=$texts")
        assertEquals(1, texts.map { it.right }.distinct().size, "texts=$texts")
        assertTrue(texts.first().left > times.maxOf { it.right }, "times=$times texts=$texts")
        // Rows do not overlap: each starts below the one before, time and text on the same top.
        texts.zipWithNext { above, below -> assertTrue(below.top >= above.bottom, "texts=$texts") }
        times.zip(texts) { time, text -> assertTrue(time.top >= text.top && time.top < text.bottom, "times=$times texts=$texts") }
    }

    @Test
    fun textsStartAtOneXWhenTurnsCrossADay() =
        runRobolectricComposeUiTest {
            rows(agentRecentActivityAcrossDays())
            assertOneTextColumn()
            val timeNodes = onAllNodesWithTag(MembersAgentRecentTurnTimeTag, useUnmergedTree = true)
            timeNodes[0].assertTextEquals("00:18")
            timeNodes[1].assertTextEquals("Jun 18, 23:57")
            timeNodes[2].assertTextEquals("Jun 18, 23:41")
        }

    @Test
    fun recentTurnTimeMatchesWebShortDateTimeAcrossLocalesAndDstTimeZones() =
        runRobolectricComposeUiTest {
            val nov21Utc = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-11-21T16:23:00Z", 0))
            val jul21Utc = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-07-21T16:23:00Z", 0))
            val nov23TodayUtc = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-11-23T16:23:00Z", 0))
            val turns =
                listOf(
                    sampleTurn("today", nov23TodayUtc),
                    sampleTurn("nov21", nov21Utc),
                    sampleTurn("jul21", jul21Utc),
                )
            // Account timezone is America/New_York (EST = UTC-5 in Nov, EDT = UTC-4 in Jul).
            var activeContext by mutableStateOf(
                RaftTimeContext(
                    localOffsetMinutes = -5 * 60,
                    todayEpochDay = raftEpochDayForDate(2026, 11, 23),
                    timeFormat = RaftTimeFormat24Hour,
                    timeZoneId = "America/New_York",
                )
            )
            setContent {
                MigrationFixtureHost {
                    Box(Modifier.width(318.dp)) {
                        MembersAgentRecentTurnRows(
                            rows = turns,
                            timeContext = activeContext,
                        )
                    }
                }
            }
            val timeNodes = onAllNodesWithTag(MembersAgentRecentTurnTimeTag, useUnmergedTree = true)
            timeNodes[0].assertTextEquals("11:23")
            timeNodes[1].assertTextEquals("Nov 21, 11:23")
            // Cross-DST historical turn resolves EDT (UTC-4) -> 12:23 instead of EST 11:23.
            timeNodes[2].assertTextEquals("Jul 21, 12:23")

            StringDesc.localeType = StringDesc.LocaleType.Custom("zh-CN")
            waitForIdle()
            timeNodes[0].assertTextEquals("11:23")
            timeNodes[1].assertTextEquals("11月21日 11:23")
            timeNodes[2].assertTextEquals("7月21日 12:23")

            StringDesc.localeType = StringDesc.LocaleType.Custom("en")
            activeContext = activeContext.copy(timeFormat = RaftTimeFormat12Hour)
            waitForIdle()
            timeNodes[0].assertTextEquals("11:23 AM")
            timeNodes[1].assertTextEquals("Nov 21, 11:23 AM")
            timeNodes[2].assertTextEquals("Jul 21, 12:23 PM")
        }

    @Test
    fun compactFinishedTurnRowsHideNoMessageSentKeepInlineErrorBadgeAndRenderSentMessagePreviews() =
        runRobolectricComposeUiTest {
            val nov21Utc = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-11-21T16:23:00Z", 0))
            val noMsgRow =
                sampleTurn("no-msg-completed", nov21Utc).copy(
                    actions = listOf(AgentActivityActionCount(AgentActivityActionKind.RunCommand, 1)),
                    messagesSent = 0,
                    lastReplyMessageId = null,
                )
            val failedRow =
                sampleTurn("failed-no-msg", nov21Utc - 60_000L).copy(
                    outcome = AgentActivityTurnOutcome.Failed,
                    actions = emptyList(),
                    messagesSent = 0,
                    lastReplyMessageId = null,
                )
            val sentChannelId = MessageId("m-ch")
            val sentDmId = MessageId("m-dm")
            val sentLoungeId = MessageId("m-lounge")
            val sentNoPlaceId = MessageId("m-noplace")
            val channelRow =
                sampleTurn("sent-ch", nov21Utc - 120_000L).copy(
                    messagesSent = 1,
                    sentMessageIds = listOf(sentChannelId),
                )
            val dmRow =
                sampleTurn("sent-dm", nov21Utc - 180_000L).copy(
                    messagesSent = 1,
                    sentMessageIds = listOf(sentDmId),
                )
            val loungeRow =
                sampleTurn("sent-lounge", nov21Utc - 240_000L).copy(
                    messagesSent = 1,
                    sentMessageIds = listOf(sentLoungeId),
                )
            val noPlaceRow =
                sampleTurn("sent-noplace", nov21Utc - 300_000L).copy(
                    messagesSent = 1,
                    sentMessageIds = listOf(sentNoPlaceId),
                )
            val previews =
                mapOf(
                    sentChannelId to SentMessagePreview("PR #7035 merged cleanly", SentMessagePlace.Channel("c1", "triage")),
                    sentDmId to SentMessagePreview("Ready for your review", SentMessagePlace.Dm),
                    sentLoungeId to SentMessagePreview("Working on tests now", SentMessagePlace.Channel("c2", "_lounge-1", loungeAgentId = "agent-reef")),
                    sentNoPlaceId to SentMessagePreview("Standalone words only", place = null),
                )
            val context =
                RaftTimeContext(
                    localOffsetMinutes = -5 * 60,
                    todayEpochDay = raftEpochDayForDate(2026, 11, 23),
                    timeFormat = RaftTimeFormat24Hour,
                    timeZoneId = "America/New_York",
                )
            setContent {
                MigrationFixtureHost {
                    Box(Modifier.width(318.dp)) {
                        MembersAgentRecentTurnRows(
                            rows = listOf(noMsgRow, failedRow, channelRow, dmRow, loungeRow, noPlaceRow),
                            timeContext = context,
                            sentPreviews = previews,
                            serverId = "srv-1",
                            resolveAgentName = { id -> if (id == "agent-reef") "Reef" else null },
                        )
                    }
                }
            }
            waitForIdle()

            // Completed no-message turn omits "No message sent" badge; only the failed row renders a badge.
            assertEquals(
                1,
                onAllNodesWithTag(MembersAgentRecentTurnBadgesTag, useUnmergedTree = true).fetchSemanticsNodes().size,
                "Only the failed turn should render a compact badge",
            )
            assertTrue(onAllNodesWithText("No message sent", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

            // Failed turn badge sits inline on the same horizontal row as "No tool calls".
            val failedTextBounds = onNodeWithText("No tool calls", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val failedBadgeBounds = onNodeWithTag(MembersAgentRecentTurnBadgesTag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue(
                failedBadgeBounds.left >= failedTextBounds.right,
                "Failed badge must sit inline to the right of actions text: badge=$failedBadgeBounds text=$failedTextBounds",
            )
            assertTrue(
                failedBadgeBounds.top < failedTextBounds.bottom && failedBadgeBounds.bottom > failedTextBounds.top,
                "Failed badge must sit on the same row as actions text: badge=$failedBadgeBounds text=$failedTextBounds",
            )

            // Sent-message preview rows render #channel, DM, Lounge title, and place-less words cleanly.
            assertEquals(4, onAllNodesWithTag(MembersAgentNowSentTag, useUnmergedTree = true).fetchSemanticsNodes().size)
            onNodeWithText("#triage", useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithText("PR #7035 merged cleanly", useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithText("DM", useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithText("Ready for your review", useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithText("Reef's Lounge", useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithText("Working on tests now", useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithText("Standalone words only", useUnmergedTree = true).fetchSemanticsNode()
        }

    @Test
    fun runningStepsShareTimeColumnShowSecondsAndStartEllipsizePaths() =
        runRobolectricComposeUiTest {
            val baseUtc = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-06-19T12:25:00Z", 0)) // 20:25:00 UTC+8
            val longCommand = "pnpm --filter @botiverse/raft-server exec vitest run src/routes/agents.api.test.ts -t \"activity-summaries\""
            val longPath = "packages/server/src/routes/agentActivityOverview/agents.ts"
            val rows = listOf(
                MembersAgentNowRow.Step(
                    AgentActivityRecentStep(
                        id = "row-7:0",
                        title = "Running command",
                        detail = longCommand,
                        startedAtEpochMillis = baseUtc + 4 * 60_000L + 48_000L, // 20:29:48
                    )
                ),
                MembersAgentNowRow.Step(
                    AgentActivityRecentStep(
                        id = "row-6:0",
                        title = "Editing file",
                        detail = longPath,
                        startedAtEpochMillis = baseUtc + 4 * 60_000L + 20_000L, // 20:29:20
                    )
                ),
                MembersAgentNowRow.Turn(sampleTurn("t1", baseUtc)), // 20:25
            )
            var activeContext by mutableStateOf(
                RaftTimeContext(
                    localOffsetMinutes = 8 * 60,
                    todayEpochDay = raftEpochDayForDate(2026, 6, 19),
                    timeFormat = RaftTimeFormat24Hour,
                )
            )
            setContent {
                MigrationFixtureHost {
                    Box(Modifier.width(318.dp)) {
                        MembersAgentNowRows(rows = rows, timeContext = activeContext)
                    }
                }
            }
            waitForIdle()

            // Shared single time column across step rows (HH:mm:ss) and turn row (HH:mm).
            assertOneTextColumn()
            val timeNodes = onAllNodesWithTag(MembersAgentRecentTurnTimeTag, useUnmergedTree = true)
            timeNodes[0].assertTextEquals("20:29:48")
            timeNodes[1].assertTextEquals("20:29:20")
            timeNodes[2].assertTextEquals("20:25")

            // Path detail keeps filename tail behind leading ellipsis; full path stays in contentDescription.
            val pathNode = onNodeWithTag(MembersAgentRecentStepPathTag, useUnmergedTree = true).fetchSemanticsNode()
            val renderedPath = pathNode.config[SemanticsProperties.Text].single().text
            assertTrue(renderedPath.startsWith("…"), "Expected start-ellipsized path, got: $renderedPath")
            assertTrue(renderedPath.endsWith("agents.ts"), "Expected filename tail preserved, got: $renderedPath")
            assertEquals(listOf(longPath), pathNode.config[SemanticsProperties.ContentDescription])

            // Command detail stays on a single line (same height as title) and sits inside the row bounds.
            val titleBounds = onAllNodesWithTag(MembersAgentRecentStepTitleTag, useUnmergedTree = true)[0].fetchSemanticsNode().boundsInRoot
            val commandNode = onNodeWithTag(MembersAgentRecentStepDetailTag, useUnmergedTree = true).fetchSemanticsNode()
            assertTrue(
                kotlin.math.abs(titleBounds.height - commandNode.boundsInRoot.height) <= 1f,
                "Command step must stay on one line: title=$titleBounds detail=${commandNode.boundsInRoot}",
            )
            assertTrue(commandNode.boundsInRoot.left > titleBounds.right, "Command detail sits after title")

            // Step rows are not individually clickable.
            val rowNodes = onAllNodesWithTag(MembersAgentRecentTurnTextTag, useUnmergedTree = true).fetchSemanticsNodes()
            assertEquals(3, rowNodes.size)
            rowNodes.forEach { node ->
                assertFalse(SemanticsActions.OnClick in node.config, "Now card rows must not be individually clickable")
            }

            // 12-hour format and cross-day localized short date + seconds.
            activeContext = activeContext.copy(timeFormat = RaftTimeFormat12Hour)
            waitForIdle()
            timeNodes[0].assertTextEquals("08:29:48 PM")
            timeNodes[1].assertTextEquals("08:29:20 PM")
            timeNodes[2].assertTextEquals("08:25 PM")

            activeContext = activeContext.copy(
                todayEpochDay = raftEpochDayForDate(2026, 6, 20),
                timeFormat = RaftTimeFormat24Hour,
            )
            waitForIdle()
            timeNodes[0].assertTextEquals("Jun 19, 20:29:48")
            timeNodes[1].assertTextEquals("Jun 19, 20:29:20")
            timeNodes[2].assertTextEquals("Jun 19, 20:25")
        }

    @Test
    fun v1AndV2NowCardsFillThreeRowsWithStepsThenFinishedTurnsAndKeepIdleUnchanged() =
        runRobolectricComposeUiTest {
            val agentId = MemberId("agent-steps-ui")
            val baseUtc = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-06-19T12:25:00Z", 0))
            val timeContext = RaftTimeContext(
                localOffsetMinutes = 8 * 60,
                todayEpochDay = raftEpochDayForDate(2026, 6, 19),
                timeFormat = RaftTimeFormat24Hour,
            )
            val finished = listOf(
                sampleTurn("t1", baseUtc - 60_000L),
                sampleTurn("t2", baseUtc - 120_000L),
                sampleTurn("t3", baseUtc - 180_000L),
                sampleTurn("t4", baseUtc - 240_000L),
            )
            fun step(n: Int) = AgentActivityRecentStep(
                id = "row-$n:0",
                title = "Running command",
                detail = "step $n",
                startedAtEpochMillis = baseUtc + n * 1_000L,
            )
            fun running(vararg steps: AgentActivityRecentStep) =
                sampleTurn("run-1", baseUtc).copy(
                    running = true,
                    outcome = AgentActivityTurnOutcome.Unknown,
                    recentSteps = steps.toList(),
                )

            var useV2 by mutableStateOf(false)
            val overviewState = MutableStateFlow(
                AgentActivityOverviewState(
                    agentId = agentId,
                    turns = finished,
                    status = AgentActivityOverviewStatus.Loaded,
                    running = running(step(1)),
                )
            )
            var openedActivity = 0

            setContent {
                val current by overviewState.collectAsState()
                MigrationFixtureHost {
                    Box(Modifier.width(350.dp)) {
                        if (useV2) {
                            AgentProfileV2NowCard(
                                agentId = agentId,
                                liveActivity = if (current.running != null) "working" else "online",
                                serverId = "srv-1",
                                otter = if (current.running != null) RaftStepStatus.Process else RaftStepStatus.Wait,
                                timeContext = timeContext,
                                activityOverview = MembersAgentActivityOverviewBinding(state = overviewState, onIntent = {}),
                                onOpenActivity = { openedActivity += 1 },
                                showStartButton = false,
                                startInProgress = false,
                                onStartAgent = {},
                                computerOfflineCard = null,
                                onOpenComputer = null,
                                onCopyComputerCommand = null,
                            ) {
                                RaftText("Working")
                            }
                        } else {
                            MembersAgentRecentActivityCard(
                                finished = current.finishedTurns,
                                running = current.running,
                                otter = if (current.running != null) RaftStepStatus.Process else RaftStepStatus.Wait,
                                timeContext = timeContext,
                                onOpenActivity = { openedActivity += 1 },
                            ) {
                                RaftText("Working")
                            }
                        }
                    }
                }
            }

            for (v2 in listOf(false, true)) {
                useV2 = v2
                // 1 step -> 1 step + 2 finished turns = 3 rows.
                overviewState.value = overviewState.value.copy(running = running(step(1)))
                waitForIdle()
                assertEquals(3, onAllNodesWithTag(MembersAgentRecentTurnTextTag, useUnmergedTree = true).fetchSemanticsNodes().size, "v2=$v2 (1 step)")
                assertEquals(1, onAllNodesWithTag(MembersAgentRecentStepTitleTag, useUnmergedTree = true).fetchSemanticsNodes().size, "v2=$v2 (1 step)")

                // 2 steps -> 2 steps + 1 finished turn = 3 rows.
                overviewState.value = overviewState.value.copy(running = running(step(2), step(1)))
                waitForIdle()
                assertEquals(3, onAllNodesWithTag(MembersAgentRecentTurnTextTag, useUnmergedTree = true).fetchSemanticsNodes().size, "v2=$v2 (2 steps)")
                assertEquals(2, onAllNodesWithTag(MembersAgentRecentStepTitleTag, useUnmergedTree = true).fetchSemanticsNodes().size, "v2=$v2 (2 steps)")

                // 5 steps -> capped at 3 newest steps, 0 turns.
                overviewState.value = overviewState.value.copy(running = running(step(5), step(4), step(3), step(2), step(1)))
                waitForIdle()
                assertEquals(3, onAllNodesWithTag(MembersAgentRecentTurnTextTag, useUnmergedTree = true).fetchSemanticsNodes().size, "v2=$v2 (5 steps)")
                assertEquals(3, onAllNodesWithTag(MembersAgentRecentStepTitleTag, useUnmergedTree = true).fetchSemanticsNodes().size, "v2=$v2 (5 steps)")
                val stepDetails = onAllNodesWithTag(MembersAgentRecentStepDetailTag, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .map { it.config[SemanticsProperties.Text].single().text }
                assertEquals(listOf("step 5", "step 4", "step 3"), stepDetails, "v2=$v2")

                // Idle -> 0 steps + 3 finished turns after focus turn.
                overviewState.value = overviewState.value.copy(running = null)
                waitForIdle()
                assertEquals(3, onAllNodesWithTag(MembersAgentRecentTurnTextTag, useUnmergedTree = true).fetchSemanticsNodes().size, "v2=$v2 (idle)")
                assertEquals(0, onAllNodesWithTag(MembersAgentRecentStepTitleTag, useUnmergedTree = true).fetchSemanticsNodes().size, "v2=$v2 (idle)")

                // Card / header still opens Activity.
                val beforeClicks = openedActivity
                onNodeWithTag(if (v2) "agent-profile-now" else "agent-now-open-activity").performClick()
                assertEquals(beforeClicks + 1, openedActivity, "v2=$v2 opens Activity")
            }
        }

    private fun sampleTurn(id: String, startedAt: Long): AgentActivityTurn =
        AgentActivityTurn(
            id = id,
            startedAtEpochMillis = startedAt,
            endedAtEpochMillis = startedAt + 5_000L,
            outcome = AgentActivityTurnOutcome.Completed,
            trigger = null,
            actions = listOf(AgentActivityActionCount(AgentActivityActionKind.RunCommand, 1)),
            toolCalls = 1,
            problems = emptyList(),
            problemCount = 0,
            messagesSent = 0,
            lastReplyMessageId = null,
        )
}
