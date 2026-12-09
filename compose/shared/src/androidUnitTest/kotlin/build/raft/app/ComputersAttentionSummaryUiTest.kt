package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.data.ANTHROPIC_VERIFICATION_PORTAL_URL
import build.raft.app.data.AppLocale
import build.raft.app.data.BundledRuntimeCatalog
import build.raft.app.data.COMPUTER_READINESS_ATTENTION_UPDATE_AVAILABLE
import build.raft.app.data.ComputerReadinessAction
import build.raft.app.data.ComputerReadinessActor
import build.raft.app.data.ComputerReadinessAttention
import build.raft.app.data.ComputerReadinessAttentionItem
import build.raft.app.data.ComputerReadinessBehaviour
import build.raft.app.data.ComputerReadinessEntry
import build.raft.app.data.ComputerReadinessFact
import build.raft.app.data.ComputerReadinessResource
import build.raft.app.data.ComputerReadinessScope
import build.raft.app.data.ComputerReadinessSnapshot
import build.raft.app.data.ComputerReadinessState
import build.raft.app.data.ComputersRackView
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.SettingsComputersSnapshot
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.MillisPerDay
import build.raft.app.model.MillisPerMinute
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests for the Computers page needs-attention top summary, header counts,
 * orange/yellow status dots, guest owner-name privacy, and runtime readiness notice
 * (`#wg-mobile-sync:#337`, botiverse/slock #14554, #14587, #14602).
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2400dp")
class ComputersAttentionSummaryUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    // 2026-11-10T12:00:00Z
    private val now = 1_794_312_000_000L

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

    private fun computer(
        id: String,
        name: String = id,
        online: Boolean = true,
        attention: ComputerReadinessAttention? = null,
        readiness: ComputerReadinessSnapshot? = null,
    ) =
        SettingsComputerSnapshot(
            id = id,
            name = name,
            daemonVersion = "",
            computerVersion = "1.0.53",
            isComputer = true,
            online = online,
            latestComputerVersion = "1.0.53",
            runtimes = listOf("claude"),
            serverNeedsAttention = attention?.let { it.count > 0 },
            attention = attention,
            readiness = readiness,
        )

    private fun ComposeUiTest.show(
        computers: List<SettingsComputerSnapshot>,
        onToolbarIntent: (RaftComputersRackToolbarIntent) -> Unit = {},
        onOpenComputer: (String) -> Unit = {},
    ) {
        val model = raftComputersListModel(ScreenLoadState.Content(SettingsComputersSnapshot(computers = computers)), nowMillis = now)
        val time = RaftTimeContext(localOffsetMinutes = 0, nowEpochMillis = now)
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(time)) {
                    RaftComputersTheme {
                        RaftSettingsComputersContent(
                            model = model,
                            onRetry = {},
                            onAddComputer = {},
                            onOpenComputer = onOpenComputer,
                            rackView = ComputersRackView.Cards,
                            toolbar = RaftComputersRackToolbarState(serverId = "server-1"),
                            onToolbarIntent = onToolbarIntent,
                            serverId = "server-1",
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun summaryHiddenOnOlderServerOrWhenNothingNeedsAttention() = runRobolectricComposeUiTest {
        show(listOf(computer("legacy-offline", online = false)))
        onNodeWithTag(COMPUTERS_ATTENTION_SUMMARY_TAG).assertDoesNotExist()
        onNodeWithTag(COMPUTERS_RACK_COUNTS_TAG).assertIsDisplayed()
        onNodeWithText("need attention", substring = true).assertDoesNotExist()
    }

    @Test
    fun summaryHiddenWhenAttentionCountAndWaitingAreZero() = runRobolectricComposeUiTest {
        show(listOf(computer("ok", attention = ComputerReadinessAttention(count = 0, items = emptyList(), waitingAgents = 0))))
        onNodeWithTag(COMPUTERS_ATTENTION_SUMMARY_TAG).assertDoesNotExist()
    }

    @Test
    fun upToThreeItemsShowOneLineEachWithSinglePhraseAndActionButton() = runRobolectricComposeUiTest {
        val verifyForOwner =
            ComputerReadinessAttention(
                count = 1,
                items =
                    listOf(
                        ComputerReadinessAttentionItem(
                            code = "verification_required",
                            resource = ComputerReadinessResource.Login("shared:claude"),
                            actor = ComputerReadinessActor.ComputerOwner,
                            actorName = "Olive",
                            action = ComputerReadinessAction.VerifyAccount,
                            agentIds = listOf("a1", "a2"),
                            agentCount = 2,
                        ),
                    ),
                waitingAgents = 0,
            )
        val updateForOwner =
            ComputerReadinessAttention(
                count = 1,
                items =
                    listOf(
                        ComputerReadinessAttentionItem(
                            code = COMPUTER_READINESS_ATTENTION_UPDATE_AVAILABLE,
                            resource = ComputerReadinessResource.Computer,
                            actor = ComputerReadinessActor.ComputerOwner,
                            actorName = "Olive",
                            action = ComputerReadinessAction.UpdateComputer,
                            agentIds = listOf("a3"),
                            agentCount = 1,
                        ),
                    ),
                waitingAgents = 3,
                waitingUntilMs = now + 5L * MillisPerMinute,
            )
        val opened = mutableListOf<String>()

        show(
            computers = listOf(computer("oak-linux", attention = verifyForOwner), computer("elm", attention = updateForOwner)),
            onOpenComputer = { opened += it },
        )

        onNodeWithTag(COMPUTERS_ATTENTION_SUMMARY_TAG).assertIsDisplayed()
        onAllNodesWithTag(COMPUTERS_ATTENTION_LINE_TAG).assertCountEquals(2)
        val phrases = onAllNodesWithTag(COMPUTERS_ATTENTION_WHAT_TAG)
        phrases.assertCountEquals(2)
        phrases[0].assertIsDisplayed().assertTextEquals("Claude Code: Account needs verification on oak-linux · 2 agents")
        phrases[1].assertIsDisplayed().assertTextEquals("Update available on elm · 1 agent")
        val actions = onAllNodesWithTag(COMPUTERS_ATTENTION_ACTION_TAG)
        actions.assertCountEquals(2)
        actions[0].assertIsDisplayed().assertTextEquals("Verify account")
        actions[1].assertIsDisplayed().assertTextEquals("Update")
        onNodeWithTag(COMPUTERS_ATTENTION_FILTER_TAG).assertDoesNotExist()
        onNodeWithTag(COMPUTERS_WAITING_LINE_TAG).assertIsDisplayed()
        onNodeWithText("3 agents waiting").assertIsDisplayed()
        onNodeWithText("back in 5m").assertIsDisplayed()
        onNodeWithTag(COMPUTERS_RACK_COUNTS_ATTENTION_TAG).assertTextEquals("2\u00A0need\u00A0attention")
        onNode(
            hasContentDescription("Claude Code: Account needs verification · Olive can verify the account"),
            useUnmergedTree = true,
        ).assertExists()

        actions[0].performClick()
        actions[1].performClick()
        assertEquals(listOf("oak-linux", "elm"), opened)
    }

    @Test
    fun singleItemForMemberShowsWhoActsInsideOnePhraseAndNoActionButton() = runRobolectricComposeUiTest {
        val memberAttention =
            ComputerReadinessAttention(
                count = 1,
                items =
                    listOf(
                        ComputerReadinessAttentionItem(
                            code = null,
                            resource = null,
                            actor = ComputerReadinessActor.ComputerOwner,
                            actorName = "Olive",
                            action = ComputerReadinessAction.Fix,
                            agentCount = 2,
                        ),
                    ),
                waitingAgents = 0,
            )
        show(listOf(computer("oak-linux", attention = memberAttention)))

        onAllNodesWithTag(COMPUTERS_ATTENTION_LINE_TAG).assertCountEquals(1)
        onNodeWithTag(COMPUTERS_ATTENTION_WHAT_TAG)
            .assertIsDisplayed()
            .assertTextEquals("Needs attention on oak-linux · 2 agents can't run · Olive can fix it")
        onNodeWithTag(COMPUTERS_ATTENTION_FILTER_TAG).assertDoesNotExist()
        onNodeWithTag(COMPUTERS_ATTENTION_ACTION_TAG).assertDoesNotExist()
        onNodeWithTag(COMPUTERS_WAITING_LINE_TAG).assertDoesNotExist()
        onNode(hasContentDescription("Needs attention · Olive can fix it"), useUnmergedTree = true).assertExists()
    }

    @Test
    fun singleItemForGuestUsesRoleCopyInsideOnePhraseWithoutOwnerName() = runRobolectricComposeUiTest {
        val guestAttention =
            ComputerReadinessAttention(
                count = 1,
                items =
                    listOf(
                        ComputerReadinessAttentionItem(
                            code = null,
                            resource = null,
                            actor = ComputerReadinessActor.ComputerOwner,
                            actorName = null,
                            action = ComputerReadinessAction.Fix,
                            agentCount = 1,
                        ),
                    ),
                waitingAgents = 0,
            )
        show(listOf(computer("oak-linux", attention = guestAttention)))

        onNodeWithTag(COMPUTERS_ATTENTION_WHAT_TAG)
            .assertIsDisplayed()
            .assertTextEquals("Needs attention on oak-linux · 1 agent can't run · The computer's owner can fix it")
        onNodeWithTag(COMPUTERS_ATTENTION_FILTER_TAG).assertDoesNotExist()
        onNodeWithTag(COMPUTERS_ATTENTION_ACTION_TAG).assertDoesNotExist()
        onNode(hasContentDescription("Needs attention · The computer's owner can fix it"), useUnmergedTree = true).assertExists()
    }

    @Test
    fun moreThanThreeItemsCollapseToStrongFilterLinkAndRestartingWindowShowsRestartingTone() = runRobolectricComposeUiTest {
        val flagged =
            ComputerReadinessAttention(
                count = 1,
                items =
                    listOf(
                        ComputerReadinessAttentionItem(
                            code = COMPUTER_READINESS_ATTENTION_UPDATE_AVAILABLE,
                            resource = ComputerReadinessResource.Computer,
                            actor = ComputerReadinessActor.ComputerOwner,
                            actorName = "Olive",
                            action = ComputerReadinessAction.UpdateComputer,
                            agentCount = 1,
                        ),
                    ),
                waitingAgents = 0,
            )
        val restartingReadiness =
            ComputerReadinessSnapshot(
                own =
                    ComputerReadinessEntry(
                        state = ComputerReadinessState.Waiting,
                        primary =
                            ComputerReadinessFact(
                                resource = ComputerReadinessResource.Computer,
                                code = "computer_restarting",
                                behaviour = ComputerReadinessBehaviour.Waiting,
                                sinceMs = now - 60_000L,
                                untilMs = now + 240_000L,
                            ),
                        scope = ComputerReadinessScope.Computer,
                    ),
            )
        val intents = mutableListOf<RaftComputersRackToolbarIntent>()

        show(
            computers =
                listOf(
                    computer("a", attention = flagged),
                    computer("b", attention = flagged.copy(waitingAgents = 4, waitingUntilMs = now + 6L * MillisPerDay)),
                    computer("c", attention = flagged),
                    computer("d", attention = flagged),
                    computer("e", online = false, attention = ComputerReadinessAttention(count = 0), readiness = restartingReadiness),
                ),
            onToolbarIntent = { intents += it },
        )

        // On the phone the counts row's "4 need attention" is the filter link (artin, dm #213): the summary
        // keeps its waiting line and does not repeat "4 computers need attention".
        onAllNodesWithTag(COMPUTERS_ATTENTION_LINE_TAG).assertCountEquals(0)
        onNodeWithTag(COMPUTERS_ATTENTION_ACTION_TAG).assertDoesNotExist()
        onNodeWithTag(COMPUTERS_ATTENTION_WHAT_TAG).assertDoesNotExist()
        onNodeWithTag(COMPUTERS_ATTENTION_FILTER_TAG).assertDoesNotExist()
        onNodeWithText("4 agents waiting").assertIsDisplayed()
        onNodeWithText("back in 6d").assertIsDisplayed()
        onNodeWithTag(COMPUTERS_RACK_COUNTS_ATTENTION_TAG).assertTextEquals("4\u00A0need\u00A0attention")
        onNode(hasContentDescription("Restarting…"), useUnmergedTree = true).assertExists()

        onNodeWithTag(COMPUTERS_RACK_COUNTS_ATTENTION_TAG).performClick()
        assertEquals(
            listOf<RaftComputersRackToolbarIntent>(
                RaftComputersRackToolbarIntent.SetStatus(RaftComputersRackStatusFilter.Attention),
            ),
            intents.toList(),
        )
    }

    @Test
    fun threeItemsStayThreeLinesWithOwnButtonsAndNoFilterLink() = runRobolectricComposeUiTest {
        val update =
            ComputerReadinessAttention(
                count = 1,
                items =
                    listOf(
                        ComputerReadinessAttentionItem(
                            code = COMPUTER_READINESS_ATTENTION_UPDATE_AVAILABLE,
                            resource = ComputerReadinessResource.Computer,
                            actor = ComputerReadinessActor.ComputerOwner,
                            actorName = "Olive",
                            action = ComputerReadinessAction.UpdateComputer,
                            agentCount = 1,
                        ),
                    ),
                waitingAgents = 0,
            )
        show(
            computers =
                listOf(
                    computer("a", attention = update),
                    computer("b", attention = update),
                    computer("c", attention = update),
                ),
        )

        onAllNodesWithTag(COMPUTERS_ATTENTION_LINE_TAG).assertCountEquals(3)
        onAllNodesWithTag(COMPUTERS_ATTENTION_ACTION_TAG).assertCountEquals(3)
        onNodeWithTag(COMPUTERS_ATTENTION_FILTER_TAG).assertDoesNotExist()
        val phrases = onAllNodesWithTag(COMPUTERS_ATTENTION_WHAT_TAG)
        phrases.assertCountEquals(3)
        phrases[0].assertTextEquals("Update available on a · 1 agent")
        phrases[1].assertTextEquals("Update available on b · 1 agent")
        phrases[2].assertTextEquals("Update available on c · 1 agent")
    }

    @Test
    fun runtimeReadinessNoticeRendersHeadingBodyAndFixedVerificationPortalLink() = runRobolectricComposeUiTest {
        val openedUrls = mutableListOf<String>()
        val readiness =
            ComputerReadinessEntry(
                state = ComputerReadinessState.Blocked,
                primary =
                    ComputerReadinessFact(
                        resource = ComputerReadinessResource.Login("shared:claude"),
                        code = "verification_required",
                        behaviour = ComputerReadinessBehaviour.Blocked,
                        sinceMs = now - 60_000L,
                    ),
                scope = ComputerReadinessScope.Computer,
                actor = ComputerReadinessActor.ComputerOwner,
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                RaftComputersTheme {
                    RaftRuntimeReadinessNotice(
                        readiness = readiness,
                        runtimeId = "claude",
                        runtimeCatalog = BundledRuntimeCatalog,
                        nowMillis = now,
                        inset = 16.dp,
                        onOpenUrl = { openedUrls += it },
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(RUNTIME_READINESS_NOTICE_TAG).assertIsDisplayed()
        onNodeWithText("This Computer's problem: Account needs verification").assertIsDisplayed()
        onNodeWithText("The computer's owner can fix it.", substring = true).assertIsDisplayed()
        onNodeWithTag(RUNTIME_READINESS_LINK_TAG)
            .assertIsDisplayed()
            .assertTextContains("Open the Anthropic verification portal", substring = true)
            .performClick()
        assertEquals(listOf(ANTHROPIC_VERIFICATION_PORTAL_URL), openedUrls)
    }
}
