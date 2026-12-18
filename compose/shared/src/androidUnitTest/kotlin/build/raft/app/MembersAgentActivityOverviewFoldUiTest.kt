package build.raft.app

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentActivityAppEvent
import build.raft.app.data.AgentActivityReplyState
import build.raft.app.data.AgentActivityTurnReply
import build.raft.app.members.MembersAgentActivityAppEventRowTag
import build.raft.app.members.MembersAgentActivityAppEvents
import build.raft.app.members.MembersAgentActivityAppEventsEarlierTag
import build.raft.app.members.MembersAgentActivityAppEventsRawLogTag
import build.raft.app.members.MembersAgentActivitySentEarlierTag
import build.raft.app.members.MembersAgentActivitySentHiddenTag
import build.raft.app.members.MembersAgentActivitySentMessageTag
import build.raft.app.members.MembersAgentActivitySentMessages
import build.raft.app.members.MembersAgentActivitySentRawLogTag
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.Res
import build.raft.app.resources.StringDesc
import build.raft.app.resources.desc
import build.raft.app.resources.format
import build.raft.app.resources.member_activity_overview_app_events_earlier_in_raw_log_one
import build.raft.app.resources.member_activity_overview_app_events_earlier_in_raw_log_other
import build.raft.app.resources.member_activity_overview_app_events_earlier_one
import build.raft.app.resources.member_activity_overview_app_events_earlier_other
import build.raft.app.resources.member_activity_overview_sent_earlier_in_raw_log_one
import build.raft.app.resources.member_activity_overview_sent_earlier_in_raw_log_other
import build.raft.app.resources.member_activity_overview_sent_earlier_one
import build.raft.app.resources.member_activity_overview_sent_earlier_other
import build.raft.app.resources.resolve
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Activity -> Overview sent messages and app events folding (botiverse/slock #19443 & #19444):
 * each turn shows its newest items oldest-first, folds older items into a muted clickable link
 * above them, expands in place with >50 unlisted items pointing to the raw log at the top, and
 * keeps hidden-places text below as plain non-clickable muted text.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp-xxhdpi")
class MembersAgentActivityOverviewFoldUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val originalLocaleType = StringDesc.localeType

    private val timeContext =
        RaftTimeContext(
            localOffsetMinutes = 8 * 60,
            todayEpochDay = raftEpochDayForDate(2026, 6, 19),
            nowEpochMillis = 1_781_870_700_000L,
        )

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = originalLocaleType
    }

    private fun sentReplies(ids: List<MessageId>): Map<MessageId, AgentActivityReplyState> =
        ids.mapIndexed { idx, id ->
            id to AgentActivityReplyState.Ready(
                AgentActivityTurnReply.Loaded(
                    content = "Body ${id.value}",
                    createdAtEpochMillis = 1_781_870_400_000L + idx * 1_000L,
                    channelId = "c1",
                )
            )
        }.toMap()

    private fun appEvent(index: Int): AgentActivityAppEvent =
        AgentActivityAppEvent(
            id = "e$index",
            appName = "Stamp",
            clientKey = "stamp",
            logoUrl = null,
            summary = "Event summary $index",
            deliveredAtEpochMillis = 1_781_869_200_000L + index * 1_000L,
        )

    @Test
    fun sentMessagesCollapsedShowsNewestThreeWithEarlierLinkAboveAndHiddenNonClickableBelow() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = StringDesc.LocaleType.Custom("en")
            val ids = (1..12).map { MessageId("m$it") }
            val replies = sentReplies(ids)

            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        MembersAgentActivitySentMessages(
                            ids = ids,
                            visible = 12,
                            hidden = 3,
                            replies = replies,
                            timeContext = timeContext,
                            onIntent = {},
                            onOpenMessage = { _, _ -> },
                            onShowRaw = {},
                            turnKey = "turn-1",
                        )
                    }
                }
            }
            waitForIdle()

            onAllNodesWithTag(MembersAgentActivitySentMessageTag).assertCountEquals(3)
            onNodeWithText("Body m10").assertExists()
            onNodeWithText("Body m11").assertExists()
            onNodeWithText("Body m12").assertExists()
            onNodeWithText("Body m1").assertDoesNotExist()
            onNodeWithText("Body m9").assertDoesNotExist()

            val earlierNode = onNodeWithTag(MembersAgentActivitySentEarlierTag)
            earlierNode.assertTextEquals("Show 9 earlier")
            earlierNode.assertHasClickAction()

            val hiddenNode = onNodeWithTag(MembersAgentActivitySentHiddenTag)
            hiddenNode.assertTextEquals("3 more in conversations you can't see")
            assertNull(hiddenNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick))

            val earlierBounds = earlierNode.getBoundsInRoot()
            val m10Bounds = onNodeWithText("Body m10").getBoundsInRoot()
            val m12Bounds = onNodeWithText("Body m12").getBoundsInRoot()
            val hiddenBounds = hiddenNode.getBoundsInRoot()
            assertTrue(earlierBounds.bottom <= m10Bounds.top, "Expected earlier link above newest rows")
            assertTrue(m10Bounds.top < m12Bounds.top, "Expected newest 3 rows in oldest-first order")
            assertTrue(hiddenBounds.top >= m12Bounds.bottom, "Expected hidden count below sent rows")

            earlierNode.performClick()
            waitForIdle()

            onNodeWithTag(MembersAgentActivitySentEarlierTag).assertDoesNotExist()
            onAllNodesWithTag(MembersAgentActivitySentMessageTag).assertCountEquals(12)
            onNodeWithText("Body m1").assertExists()
            val expandedM1Bounds = onNodeWithText("Body m1").getBoundsInRoot()
            val expandedM12Bounds = onNodeWithText("Body m12").getBoundsInRoot()
            assertTrue(expandedM1Bounds.top < expandedM12Bounds.top, "Expected expanded rows in oldest-first order")
        }

    @Test
    fun sentMessagesPastFiftyCapCountsUnlistedInFoldAndShowsClickableRawLogLinkAtTopWhenExpanded() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = StringDesc.LocaleType.Custom("en")
            val listed = (6..55).map { MessageId("m$it") }
            val replies = sentReplies(listed)
            var rawOpened = 0

            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        MembersAgentActivitySentMessages(
                            ids = listed,
                            visible = 55,
                            hidden = 0,
                            replies = replies,
                            timeContext = timeContext,
                            onIntent = {},
                            onOpenMessage = { _, _ -> },
                            onShowRaw = { rawOpened += 1 },
                            turnKey = "turn-cap",
                        )
                    }
                }
            }
            waitForIdle()

            onAllNodesWithTag(MembersAgentActivitySentMessageTag).assertCountEquals(3)
            onNodeWithTag(MembersAgentActivitySentEarlierTag).assertTextEquals("Show 52 earlier")
            onNodeWithTag(MembersAgentActivitySentRawLogTag).assertDoesNotExist()
            onNodeWithText("not listed", substring = true).assertDoesNotExist()

            onNodeWithTag(MembersAgentActivitySentEarlierTag).performClick()
            waitForIdle()

            onNodeWithTag(MembersAgentActivitySentEarlierTag).assertDoesNotExist()
            onAllNodesWithTag(MembersAgentActivitySentMessageTag).assertCountEquals(50)
            val rawLogNode = onNodeWithTag(MembersAgentActivitySentRawLogTag)
            rawLogNode.assertTextEquals("Show 5 earlier in the raw log")
            rawLogNode.assertHasClickAction()

            val rawBounds = rawLogNode.getBoundsInRoot()
            val firstCardBounds = onNodeWithText("Body m6").getBoundsInRoot()
            assertTrue(rawBounds.bottom <= firstCardBounds.top, "Expected raw log link above expanded rows")

            rawLogNode.performClick()
            waitForIdle()
            assertEquals(1, rawOpened)
        }

    @Test
    fun sentMessagesPastFiftyCapRendersNonClickableMutedTextWhenNoRawLogCallback() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = StringDesc.LocaleType.Custom("en")
            val listed = (6..55).map { MessageId("m$it") }
            val replies = sentReplies(listed)

            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        MembersAgentActivitySentMessages(
                            ids = listed,
                            visible = 55,
                            hidden = 0,
                            replies = replies,
                            timeContext = timeContext,
                            onIntent = {},
                            onOpenMessage = { _, _ -> },
                            onShowRaw = null,
                            turnKey = "turn-cap-no-raw",
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithTag(MembersAgentActivitySentEarlierTag).performClick()
            waitForIdle()

            val rawLogNode = onNodeWithTag(MembersAgentActivitySentRawLogTag)
            rawLogNode.assertTextEquals("Show 5 earlier in the raw log")
            assertNull(rawLogNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick))
        }

    @Test
    fun runningTurnGainingSentMessageKeepsNewestThreeWithoutGrowing() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = StringDesc.LocaleType.Custom("en")
            val initialIds = (1..12).map { MessageId("m$it") }
            val nextIds = initialIds + MessageId("m13")
            val allReplies = sentReplies(nextIds)
            val idsState = mutableStateOf(initialIds)

            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        MembersAgentActivitySentMessages(
                            ids = idsState.value,
                            visible = idsState.value.size,
                            hidden = 0,
                            replies = allReplies,
                            timeContext = timeContext,
                            onIntent = {},
                            onOpenMessage = { _, _ -> },
                            onShowRaw = {},
                            turnKey = "running:1",
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithTag(MembersAgentActivitySentEarlierTag).assertTextEquals("Show 9 earlier")
            onNodeWithText("Body m10").assertExists()

            runOnIdle { idsState.value = nextIds }
            waitForIdle()

            onAllNodesWithTag(MembersAgentActivitySentMessageTag).assertCountEquals(3)
            onNodeWithTag(MembersAgentActivitySentEarlierTag).assertTextEquals("Show 10 earlier")
            onNodeWithText("Body m10").assertDoesNotExist()
            onNodeWithText("Body m11").assertExists()
            onNodeWithText("Body m13").assertExists()
        }

    @Test
    fun appEventsFoldShowsNewestFiveWithEarlierAboveAndRawLogOverflowWhenExpanded() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = StringDesc.LocaleType.Custom("en")
            val events = (8..57).map(::appEvent)
            var rawOpened = 0

            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        MembersAgentActivityAppEvents(
                            events = events,
                            count = 57,
                            timeContext = timeContext,
                            onShowRaw = { rawOpened += 1 },
                            turnKey = "turn-events",
                        )
                    }
                }
            }
            waitForIdle()

            onAllNodesWithTag(MembersAgentActivityAppEventRowTag).assertCountEquals(5)
            onNodeWithText("Event summary 53").assertExists()
            onNodeWithText("Event summary 57").assertExists()
            onNodeWithText("Event summary 8").assertDoesNotExist()

            val earlierNode = onNodeWithTag(MembersAgentActivityAppEventsEarlierTag)
            earlierNode.assertTextEquals("Show 52 earlier")
            earlierNode.assertHasClickAction()
            val earlierBounds = earlierNode.getBoundsInRoot()
            val firstVisibleBounds = onNodeWithText("Event summary 53").getBoundsInRoot()
            assertTrue(earlierBounds.bottom <= firstVisibleBounds.top, "Expected app-events earlier link above rows")

            earlierNode.performClick()
            waitForIdle()

            onNodeWithTag(MembersAgentActivityAppEventsEarlierTag).assertDoesNotExist()
            onAllNodesWithTag(MembersAgentActivityAppEventRowTag).assertCountEquals(50)
            val rawLogNode = onNodeWithTag(MembersAgentActivityAppEventsRawLogTag)
            rawLogNode.assertTextEquals("Show 7 earlier in the raw log")
            rawLogNode.assertHasClickAction()

            val rawBounds = rawLogNode.getBoundsInRoot()
            val firstExpandedBounds = onNodeWithText("Event summary 8").getBoundsInRoot()
            assertTrue(rawBounds.bottom <= firstExpandedBounds.top, "Expected app-events raw log link above expanded rows")

            rawLogNode.performClick()
            waitForIdle()
            assertEquals(1, rawOpened)
        }

    @Test
    fun appEventsRawLogOverflowIsNonClickableWhenNoRawLogCallback() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = StringDesc.LocaleType.Custom("en")
            val events = (8..57).map(::appEvent)

            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        MembersAgentActivityAppEvents(
                            events = events,
                            count = 57,
                            timeContext = timeContext,
                            onShowRaw = null,
                            turnKey = "turn-events-no-raw",
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithTag(MembersAgentActivityAppEventsEarlierTag).performClick()
            waitForIdle()

            val rawLogNode = onNodeWithTag(MembersAgentActivityAppEventsRawLogTag)
            rawLogNode.assertTextEquals("Show 7 earlier in the raw log")
            assertNull(rawLogNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick))
        }

    @Test
    fun localizedEarlierAndRawLogStringsMatchWebAcrossAllEightLocales() {
        fun earlier(tag: String, count: Int, appEvents: Boolean = false): String {
            StringDesc.localeType = StringDesc.LocaleType.Custom(tag)
            val desc = when {
                appEvents && count == 1 -> Res.string.member_activity_overview_app_events_earlier_one.desc()
                appEvents -> Res.string.member_activity_overview_app_events_earlier_other.format(count)
                count == 1 -> Res.string.member_activity_overview_sent_earlier_one.desc()
                else -> Res.string.member_activity_overview_sent_earlier_other.format(count)
            }
            return desc.resolve()
        }

        fun rawLog(tag: String, count: Int, appEvents: Boolean = false): String {
            StringDesc.localeType = StringDesc.LocaleType.Custom(tag)
            val desc = when {
                appEvents && count == 1 -> Res.string.member_activity_overview_app_events_earlier_in_raw_log_one.desc()
                appEvents -> Res.string.member_activity_overview_app_events_earlier_in_raw_log_other.format(count)
                count == 1 -> Res.string.member_activity_overview_sent_earlier_in_raw_log_one.desc()
                else -> Res.string.member_activity_overview_sent_earlier_in_raw_log_other.format(count)
            }
            return desc.resolve()
        }

        for (appEvents in listOf(false, true)) {
            assertEquals("Show 1 earlier", earlier("en", 1, appEvents))
            assertEquals("Show 9 earlier", earlier("en", 9, appEvents))
            assertEquals("Show 1 earlier in the raw log", rawLog("en", 1, appEvents))
            assertEquals("Show 5 earlier in the raw log", rawLog("en", 5, appEvents))

            assertEquals("更早的 9 条", earlier("zh-CN", 9, appEvents))
            assertEquals("更早的 5 条在原始日志里", rawLog("zh-CN", 5, appEvents))

            assertEquals("更早的 9 則", earlier("zh-TW", 9, appEvents))
            assertEquals("更早的 5 則在原始記錄裡", rawLog("zh-TW", 5, appEvents))

            assertEquals("以前の 9 件", earlier("ja", 9, appEvents))
            assertEquals("以前の 5 件は生ログにあります", rawLog("ja", 5, appEvents))

            assertEquals("이전 9개 보기", earlier("ko", 9, appEvents))
            assertEquals("이전 5개는 원시 로그에 있음", rawLog("ko", 5, appEvents))

            assertEquals("Mostrar 1 anterior", earlier("es", 1, appEvents))
            assertEquals("Mostrar 9 anteriores", earlier("es", 9, appEvents))
            assertEquals("1 anterior en el registro sin procesar", rawLog("es", 1, appEvents))
            assertEquals("5 anteriores en el registro sin procesar", rawLog("es", 5, appEvents))

            assertEquals("Mostrar 1 anterior", earlier("pt-BR", 1, appEvents))
            assertEquals("Mostrar 9 anteriores", earlier("pt-BR", 9, appEvents))
            assertEquals("1 anterior no registro bruto", rawLog("pt-BR", 1, appEvents))
            assertEquals("5 anteriores no registro bruto", rawLog("pt-BR", 5, appEvents))

            assertEquals("Показать 1 более раннее", earlier("ru", 1, appEvents))
            assertEquals("Показать 2 более ранних", earlier("ru", 2, appEvents))
            assertEquals("Показать 5 более ранних", earlier("ru", 5, appEvents))
            assertEquals("Показать 21 более раннее", earlier("ru", 21, appEvents))
            assertEquals("Ещё 1 более раннее — в подробном журнале", rawLog("ru", 1, appEvents))
            assertEquals("Ещё 2 более ранних — в подробном журнале", rawLog("ru", 2, appEvents))
            assertEquals("Ещё 5 более ранних — в подробном журнале", rawLog("ru", 5, appEvents))
            assertEquals("Ещё 21 более раннее — в подробном журнале", rawLog("ru", 21, appEvents))
        }
    }
}
