package build.raft.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.AppLocale
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.AgentUsageTestTags
import build.raft.app.members.MembersAgentsView
import build.raft.app.members.MembersUsageTestTags
import build.raft.app.model.MemberProfile
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Members › Agents › Usage on a phone (web `MembersAgentUsage.tsx`, #proj-o11y:#63): who gets the
 * Details / Usage switch, the one aggregate read, the summary, the ranked rows, the sort menu, and
 * a row opening the agent's Usage tab.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2400dp")
class MembersAgentUsageListUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private fun androidx.compose.ui.test.ComposeUiTest.row(id: String): SemanticsNodeInteraction =
        onNodeWithTag("${MembersUsageTestTags.RowPrefix}$id")

    private fun androidx.compose.ui.test.ComposeUiTest.rowOrder(): List<String> =
        listOf("agent-tenny", "agent-lagoon", "agent-volta", "agent-quarry")
            .sortedBy { row(it).fetchSemanticsNode().boundsInRoot.top }

    @Test
    fun usageViewReadsOnceForAllAgentsRanksThemAndOpensTheAgentsUsageTab(): Unit =
        runRobolectricComposeUiTest {
            val api = FakeMembersAgentUsageApi()
            var opened: MemberProfile? = null
            setContent {
                MembersAgentUsageFixture.Page(api = api, initialAgentsView = MembersAgentsView.Details, onOpenAgentUsage = { opened = it })
            }
            // Details first: nothing read until Usage is picked.
            onNodeWithTag(MembersUsageTestTags.ViewSwitch, useUnmergedTree = true).assertExists()
            waitForIdle()
            assertEquals(0, api.requests.size)

            onNodeWithTag(MembersUsageTestTags.ViewUsage, useUnmergedTree = true).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(MembersUsageTestTags.Total, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            // One read of the 7-day window and the one before it, with no agents= filter.
            assertEquals(1, api.requests.size)
            assertEquals("2026-03-01", api.requests.single().first)
            assertEquals("2026-03-14", api.requests.single().second)
            assertNull(api.requests.single().third)

            // 654K + 163K + 25K over the last 7 days, cache reads off.
            onNodeWithTag(MembersUsageTestTags.Total, useUnmergedTree = true).assertTextContains("842K")
            // A phone's card (web #18762): the count alone, the period in its own dropdown, no
            // cache-reads switch, no reporting line, no readout over the bars: the legend has the figures.
            onNodeWithTag(MembersUsageTestTags.SummaryHeading).assertTextEquals("4 agents you can see")
            onNodeWithText("excl. cache reads").assertExists()
            onAllNodesWithTag(MembersUsageTestTags.CacheReads, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag(MembersUsageTestTags.Reporting, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag(AgentUsageTestTags.Readout, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag(AgentUsageTestTags.LegendTokens, useUnmergedTree = true).fetchSemanticsNodes().let { assertTrue(it.isNotEmpty()) }
            assertEquals(listOf("agent-tenny", "agent-lagoon", "agent-volta", "agent-quarry"), rowOrder())
            row("agent-tenny").assertTextContains("654K", substring = true)
            // The share is said, not shown.
            row("agent-tenny").assert(hasContentDescription("Share of total 77.7%", substring = true))
            row("agent-quarry").assertTextContains("Computer needs an update", substring = true)
            row("agent-quarry").assertTextContains("—", substring = true)

            row("agent-lagoon").performClick()
            assertEquals("agent-lagoon", opened?.id?.value)
        }

    @Test
    fun sortMenuOrdersByNameAndFlipsTheOrder(): Unit =
        runRobolectricComposeUiTest {
            setContent { MembersAgentUsageFixture.Page(api = FakeMembersAgentUsageApi()) }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(MembersUsageTestTags.SortTrigger, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(MembersUsageTestTags.SortTrigger).assert(hasContentDescription("Sort: Tokens, Highest first"))
            onNodeWithTag(MembersUsageTestTags.SortTrigger, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("${MembersUsageTestTags.SortKeyPrefix}Change").assertTextEquals("Change in tokens")
            onNodeWithTag("${MembersUsageTestTags.SortKeyPrefix}Name", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf("agent-lagoon", "agent-quarry", "agent-tenny", "agent-volta"), rowOrder())

            onNodeWithTag(MembersUsageTestTags.SortTrigger, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(MembersUsageTestTags.SortDescending).assertTextContains("Z to A").performClick()
            waitForIdle()
            assertEquals(listOf("agent-volta", "agent-tenny", "agent-quarry", "agent-lagoon"), rowOrder())
            onNodeWithTag(MembersUsageTestTags.SortTrigger).assert(hasContentDescription("Sort: Name, Z to A"))
        }

    @Test
    fun pickingADayOnTheBarsNarrowsTheTotal(): Unit =
        runRobolectricComposeUiTest {
            setContent { MembersAgentUsageFixture.Page(api = FakeMembersAgentUsageApi()) }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(MembersUsageTestTags.Total, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("agent-usage-bar-2026-03-13", useUnmergedTree = true).performClick()
            waitForIdle()
            // 160K + 22K + 3K on 03-13, against the same weekday a week earlier.
            onNodeWithTag(MembersUsageTestTags.Total, useUnmergedTree = true).assertTextContains("185K")
            onNodeWithTag(MembersUsageTestTags.Change).assertTextContains("vs", substring = true)
        }

    @Test
    fun noSwitchWithoutAnAgentTheReaderMayInspectOrWhenTheServerAnswersForNone(): Unit =
        runRobolectricComposeUiTest {
            // A member who created none of the agents (Tenny is Artea's): no switch, no read.
            val api = FakeMembersAgentUsageApi()
            setContent { MembersAgentUsageFixture.Page(api = api, viewerRole = "member", initialAgentsView = MembersAgentsView.Details) }
            waitForIdle()
            onAllNodesWithTag(MembersUsageTestTags.ViewSwitch, useUnmergedTree = true).assertCountEquals(0)
            assertEquals(0, api.requests.size)
        }

    @Test
    fun answerWithNoListedAgentHidesTheSwitch(): Unit =
        runRobolectricComposeUiTest {
            val api =
                FakeMembersAgentUsageApi { from, to ->
                    HomeNetworkResponse(code = 200, bodyText = MembersAgentUsageFixture.responseJson(from, to, agentIds = listOf("agent-archived")))
                }
            setContent { MembersAgentUsageFixture.Page(api = api) }
            waitUntil(timeoutMillis = 5_000) { api.requests.isNotEmpty() }
            waitForIdle()
            onAllNodesWithTag(MembersUsageTestTags.ViewSwitch, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag(MembersUsageTestTags.View, useUnmergedTree = true).assertCountEquals(0)
        }

    @Test
    fun failedReadOffersRetry(): Unit =
        runRobolectricComposeUiTest {
            var fail = true
            val api =
                FakeMembersAgentUsageApi { from, to ->
                    if (fail) HomeNetworkResponse(code = 500, bodyText = "{}") else HomeNetworkResponse(code = 200, bodyText = MembersAgentUsageFixture.responseJson(from, to))
                }
            setContent { MembersAgentUsageFixture.Page(api = api) }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(MembersUsageTestTags.Retry, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            fail = false
            onNodeWithTag(MembersUsageTestTags.Retry, useUnmergedTree = true).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(MembersUsageTestTags.Total, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(2, api.requests.size)
        }
}
