package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.dp
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.formatFailedTurnNotice
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.AgentFailedTurnFailureClass
import build.raft.app.model.AgentFailedTurnNotice
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ThreadAgentStatusRowHeight
import build.raft.app.thread.ThreadAgentTypingLineHeight
import build.raft.app.thread.ThreadAgentTypingUi
import build.raft.app.thread.ThreadBottomLine
import build.raft.app.thread.ThreadBottomStatusOverlay
import build.raft.app.thread.ThreadComposerDock
import build.raft.app.thread.ThreadFailedTurnRow
import build.raft.app.thread.ThreadFailedTurnsUi
import build.raft.app.thread.ThreadTypingAgent
import build.raft.app.thread.ThreadWorkerConversationRow
import build.raft.app.thread.ThreadWorkerConversationUi
import build.raft.app.thread.WorkerLineParts
import build.raft.app.thread.WorkerLineScope
import build.raft.app.thread.WorkerLineTone
import build.raft.app.thread.rememberAgentFailedTurnStrings
import build.raft.designsystem.components.LocalRaftToastAvoidanceActive
import build.raft.designsystem.components.LocalRaftToastHostState
import build.raft.designsystem.components.RaftMessageListJumpControls
import build.raft.designsystem.components.RaftMessageListJumpPill
import build.raft.designsystem.components.RaftToastHost
import build.raft.designsystem.components.RaftToastHostState
import build.raft.designsystem.components.RaftToastViewportOffset
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.abs
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #proj-mobile:#643 / #proj-mobile:#665 (artin, #proj-mobile:7ebe2479): the "@X isn't in #channel ·
 * Add / Ignore" card is a pure floating overlay pinned directly [ThreadComposerFloatingCardGap]
 * above the composer. It coming or going moves neither the list nor the composer, it stays tappable
 * and readable there, it stays pinned directly above the composer even when a status row is active
 * (suppressing the status row while shown so only the mention card is visible, and restoring it on
 * dismiss), and bottom jump controls / toasts stay clear above it.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ThreadMentionCardFloatUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun listAndComposerDoNotMoveWhenTheCardAppearsAndGoes() =
        runRobolectricComposeUiTest {
            var showCard by mutableStateOf(false)
            setContent { Page(showCard = showCard) }

            val listBefore = onNodeWithTag(ListTag).getBoundsInRoot()
            val composerBefore = onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot()
            onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).assertDoesNotExist()

            showCard = true
            waitForIdle()
            onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).assertIsDisplayed()
            assertSameBounds(listBefore, onNodeWithTag(ListTag).getBoundsInRoot(), "the list moved when the card appeared")
            assertSameBounds(composerBefore, onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot(), "the composer moved when the card appeared")
            val card = onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).getBoundsInRoot()
            // Over the list's end, its bottom 6dp above the composer's top edge.
            assertTrue(card.top < listBefore.bottom, "card $card is not over the list $listBefore")
            assertNear(composerBefore.top - ThreadComposerFloatingCardGap, card.bottom, "card $card is not pinned above the composer $composerBefore")

            showCard = false
            waitForIdle()
            onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).assertDoesNotExist()
            assertSameBounds(listBefore, onNodeWithTag(ListTag).getBoundsInRoot(), "the list moved when the card went")
            assertSameBounds(composerBefore, onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot(), "the composer moved when the card went")
        }

    @Test
    fun theFloatingCardTakesTaps() =
        runRobolectricComposeUiTest {
            val events = mutableListOf<Pair<String, String?>>()
            setContent { Page(showCard = true, onEvent = { action, value -> events += action to value }) }

            onNode(hasText("Ignore") and hasClickAction()).assertIsDisplayed().performClick()
            onNode(hasText("Add") and hasClickAction()).performClick()
            waitForIdle()
            assertEquals<List<Pair<String, String?>>>(listOf("dismissMention" to "res-volta", "inviteMention" to "res-volta"), events)
        }

    @Test
    fun theCardStaysPinnedDirectlyAboveComposerEvenWhenOccupiedAboveComposerIsSet() =
        runRobolectricComposeUiTest {
            val floatStack = ThreadComposerFloatStack()
            setContent { Page(showCard = true, floatStack = floatStack) }
            val composer = onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot()
            val list = onNodeWithTag(ListTag).getBoundsInRoot()
            val alone = onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).getBoundsInRoot()
            assertNear(composer.top - ThreadComposerFloatingCardGap, alone.bottom, "card not pinned 6dp above composer")

            // Even if occupiedAboveComposer is non-zero, the mention card stays pinned directly
            // 6dp above the composer rather than stacking on top of the status row.
            floatStack.occupiedAboveComposer = 38.dp
            waitForIdle()
            val withOccupied = onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).getBoundsInRoot()
            assertNear(composer.top - ThreadComposerFloatingCardGap, withOccupied.bottom, "card lifted off composer edge")
            assertNear(alone.bottom, withOccupied.bottom, "card moved vertically when occupiedAboveComposer changed")
            assertNear(alone.height, withOccupied.height, "the card changed height")
            assertSameBounds(list, onNodeWithTag(ListTag).getBoundsInRoot(), "the list moved")
            assertSameBounds(composer, onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot(), "the composer moved")
        }

    @Test
    fun theStandaloneComposerKeepsTheCardInside() =
        runRobolectricComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalThreadComposerMentionCardFloats provides false) {
                    Page(showCard = true)
                }
            }
            onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).assertDoesNotExist()
            onNodeWithTag(PendingMentionActionRowTargetTestTag, useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun mentionCardPinsDirectlyAboveComposerHidesAllStatusRowsAndRestoresOnDismiss() =
        runRobolectricComposeUiTest {
            val floatStack = ThreadComposerFloatStack()
            var showCard by mutableStateOf(false)
            // 1 = typing line, 2 = worker line, 3 = status chips (working), 4 = failed-turn line
            var mode by mutableStateOf(1)
            setContent {
                Page(
                    showCard = showCard,
                    floatStack = floatStack,
                    listOverlay = {
                        val failedTurns = rememberSampleFailedTurns()
                        val bottomLine =
                            when (mode) {
                                1 -> ThreadBottomLine.TypingLine
                                2 -> ThreadBottomLine.WorkerLine
                                3 -> ThreadBottomLine.StatusChips
                                4 -> ThreadBottomLine.FailedTurnLine
                                else -> ThreadBottomLine.None
                            }
                        val lineHeight =
                            if (bottomLine == ThreadBottomLine.StatusChips) {
                                ThreadAgentStatusRowHeight
                            } else {
                                ThreadAgentTypingLineHeight
                            }
                        ThreadBottomStatusOverlay(
                            shareSelectionCaptureActive = false,
                            agentTypingLineShown = bottomLine != ThreadBottomLine.None,
                            bottomLine = bottomLine,
                            bottomLineHeight = lineHeight,
                            agentTyping =
                                when (mode) {
                                    1 -> kirbyTyping()
                                    3 -> kirbyWorking()
                                    else -> null
                                },
                            failedTurns = if (mode == 4) failedTurns else null,
                            workerConversation = if (mode == 2) kirbyWorkerLine() else null,
                        )
                    },
                )
            }

            val composer = onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot()

            fun assertStatusVisible(currentMode: Int) {
                when (currentMode) {
                    1 -> onNode(hasContentDescription("Kirby is typing…")).assertIsDisplayed()
                    2 -> onNodeWithTag("worker-conversation-line").assertIsDisplayed()
                    3 -> onNodeWithTag("agent-status-row").assertIsDisplayed()
                    4 -> onNodeWithTag("agent-failed-turn-line").assertIsDisplayed()
                }
            }

            fun assertStatusHidden(currentMode: Int) {
                when (currentMode) {
                    1 -> onNode(hasContentDescription("Kirby is typing…")).assertDoesNotExist()
                    2 -> onNodeWithTag("worker-conversation-line").assertDoesNotExist()
                    3 -> onNodeWithTag("agent-status-row").assertDoesNotExist()
                    4 -> onNodeWithTag("agent-failed-turn-line").assertDoesNotExist()
                }
            }

            for (currentMode in 1..4) {
                mode = currentMode
                showCard = false
                waitForIdle()
                assertStatusVisible(currentMode)
                onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).assertDoesNotExist()

                // Showing the mention card hides the status row completely ("only the mention card")
                // and pins the card directly 6dp above the composer frame.
                showCard = true
                waitForIdle()
                assertStatusHidden(currentMode)
                val card = onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).assertIsDisplayed().getBoundsInRoot()
                assertNear(
                    composer.top - ThreadComposerFloatingCardGap,
                    card.bottom,
                    "mode=$currentMode card did not pin 6dp directly above composer",
                )

                // Dismissing the mention card restores the status row immediately.
                showCard = false
                waitForIdle()
                onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).assertDoesNotExist()
                assertStatusVisible(currentMode)
            }
        }

    @Test
    fun jumpControlsAndToastsStayAboveTheFloatingMentionCardOrStatusLine() =
        runRobolectricComposeUiTest {
            val floatStack = ThreadComposerFloatStack()
            val toastHostState = RaftToastHostState()
            var showCard by mutableStateOf(false)
            var showTyping by mutableStateOf(false)
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    Box(Modifier.fillMaxSize()) {
                        CompositionLocalProvider(
                            LocalRaftToastHostState provides toastHostState,
                            LocalRaftToastAvoidanceActive provides true,
                        ) {
                            Page(
                                showCard = showCard,
                                floatStack = floatStack,
                                listOverlay = {
                                    ThreadBottomStatusOverlay(
                                        shareSelectionCaptureActive = false,
                                        agentTypingLineShown = showTyping,
                                        bottomLine = if (showTyping) ThreadBottomLine.TypingLine else ThreadBottomLine.None,
                                        bottomLineHeight = ThreadAgentTypingLineHeight,
                                        agentTyping = if (showTyping) kirbyTyping() else null,
                                        failedTurns = null,
                                        workerConversation = null,
                                    )
                                    RaftMessageListJumpControls(
                                        modifier =
                                            Modifier
                                                .align(Alignment.BottomCenter)
                                                .padding(bottom = floatStack.jumpControlsBottomInset),
                                    ) {
                                        RaftMessageListJumpPill(
                                            text = "Back to bottom",
                                            onClick = {},
                                            modifier = Modifier.testTag(JumpPillTag),
                                        )
                                    }
                                },
                            )
                            RaftToastHost(toastHostState)
                        }
                    }
                }
            }

            val composer = onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot()
            val pillAtRest = onNodeWithTag(JumpPillTag).getBoundsInRoot()
            assertEquals(0.dp, floatStack.jumpControlsBottomInset)

            // Mention card alone lifts both jump pill and toast cleanly above the card.
            showCard = true
            runOnIdle { toastHostState.show("Copied link") }
            waitForIdle()
            val cardAlone = onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).getBoundsInRoot()
            val pillOverCard = onNodeWithTag(JumpPillTag).getBoundsInRoot()
            val toastOverCard = onNodeWithText("Copied link").getBoundsInRoot()
            assertNear(composer.top - ThreadComposerFloatingCardGap, cardAlone.bottom, "card not pinned 6dp above composer")
            assertTrue(pillOverCard.bottom < cardAlone.top, "jump pill $pillOverCard overlapped mention card $cardAlone")
            assertTrue(pillOverCard.bottom < pillAtRest.bottom, "jump pill did not lift above mention card")
            assertTrue(
                toastOverCard.bottom <= cardAlone.top - RaftToastViewportOffset + 1.dp,
                "toast $toastOverCard did not clear mention card $cardAlone by $RaftToastViewportOffset",
            )

            // Activating a status line while the mention card is shown keeps the status line hidden,
            // keeps the mention card pinned directly above the composer, and keeps jump pill + toast
            // at the exact same height (no stacking on top of the status line).
            showTyping = true
            waitForIdle()
            onNode(hasContentDescription("Kirby is typing…")).assertDoesNotExist()
            val cardWithTypingActive = onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).getBoundsInRoot()
            val pillWithTypingActive = onNodeWithTag(JumpPillTag).getBoundsInRoot()
            val toastWithTypingActive = onNodeWithText("Copied link").getBoundsInRoot()
            assertNear(cardAlone.bottom, cardWithTypingActive.bottom, "card shifted when status row activated underneath")
            assertNear(pillOverCard.bottom, pillWithTypingActive.bottom, "jump pill shifted when status row was covered")
            assertTrue(pillWithTypingActive.bottom < cardWithTypingActive.top, "jump pill overlapped mention card")
            assertTrue(
                toastWithTypingActive.bottom <= cardWithTypingActive.top - RaftToastViewportOffset + 1.dp,
                "toast $toastWithTypingActive did not clear mention card $cardWithTypingActive",
            )

            // Clearing card restores the typing line and drops jump controls back down to typing line clearance.
            showCard = false
            waitForIdle()
            val typingBounds = onNode(hasContentDescription("Kirby is typing…")).assertIsDisplayed().getBoundsInRoot()
            val pillOverTyping = onNodeWithTag(JumpPillTag).getBoundsInRoot()
            assertTrue(pillOverTyping.bottom < typingBounds.top, "jump pill $pillOverTyping overlapped typing line $typingBounds")
            assertTrue(pillOverTyping.bottom > pillWithTypingActive.bottom, "jump pill did not drop after mention card cleared")
        }

    @androidx.compose.runtime.Composable
    private fun Page(
        showCard: Boolean,
        floatStack: ThreadComposerFloatStack? = null,
        onEvent: (String, String?) -> Unit = { _, _ -> },
        listOverlay: @androidx.compose.runtime.Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {},
    ) {
        RaftTheme(appearance = RaftAppearance.Light) {
            val portal = remember { ThreadComposerSuggestionPortalState() }
            CompositionLocalProvider(
                LocalThreadComposerSuggestionPortal provides portal,
                LocalThreadComposerFloatStack provides floatStack,
            ) {
                // As ThreadRouteScaffold: the list's box over the composer dock.
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth().testTag(ListTag)) {
                        listOverlay()
                    }
                    ThreadComposerDock {
                        ThreadComposerContent(
                            payload =
                                RaftThreadComposerPayload(
                                    instanceId = "float",
                                    placeholder = "Message #general",
                                    pendingMentionActions = if (showCard) listOf(voltaNotInChannel) else emptyList(),
                                ),
                            onEvent = { action, value, _, _ -> onEvent(action, value) },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }
            ThreadComposerSuggestionPortalHost(portal)
        }
    }

    @androidx.compose.runtime.Composable
    private fun rememberSampleFailedTurns(): ThreadFailedTurnsUi {
        val strings = rememberAgentFailedTurnStrings()
        return remember(strings) {
            val notice =
                AgentFailedTurnNotice(
                    turnId = "turn-kirby",
                    agentId = MemberId("a-1"),
                    serverId = ServerId("srv-1"),
                    channelId = ChannelId("ch-1"),
                    parentMessageId = null,
                    failureClass = AgentFailedTurnFailureClass.RuntimeError,
                    resetsAt = null,
                    partialOutput = false,
                    canRetry = true,
                    canManage = true,
                    managerDisplayName = null,
                    providerName = "Claude",
                    runtimeName = "Claude Code",
                    authKind = null,
                    createdAt = "2026-12-02T10:00:00.000Z",
                )
            val row =
                ThreadFailedTurnRow(
                    notice = notice,
                    agentId = "a-1",
                    agentName = "Kirby",
                    avatarWireValue = null,
                    formatted = formatFailedTurnNotice(strings, notice, "Kirby", nowMs = 0L),
                    retrying = false,
                    rawDetailState = null,
                )
            ThreadFailedTurnsUi(
                serverId = "srv-1",
                rows = listOf(row),
                multipleTriggerLabel = "1 agent couldn't reply",
                popoverTitle = strings.popoverTitle,
                detailSectionLabel = "Details",
                detailLoadingLabel = "Loading details…",
                copyDetailsLabel = "Copy details",
                viewLogsLabel = strings.actionViewLogs,
                resetConfirmTitle = "Reset session?",
                resetConfirmBodyTemplate = "{agent}",
                resetSessionLabel = strings.actionResetSession,
                onRetry = { _, _ -> },
                onLoadRawDetail = {},
                onCopyDetails = {},
                onOpenAgent = {},
                onResetSession = { _, _ -> },
            )
        }
    }

    private companion object {
        const val ListTag = "float-test-list"
        const val JumpPillTag = "float-test-jump-pill"

        fun kirbyTyping() =
            ThreadAgentTypingUi(
                serverId = "srv-1",
                agents = listOf(ThreadTypingAgent("a-1", "Kirby", null)),
            )

        fun kirbyWorking() =
            ThreadAgentTypingUi(
                serverId = "srv-1",
                agents = listOf(ThreadTypingAgent("a-1", "Kirby", null)),
                working = emptyList(),
                workingNow =
                    RaftWorkingNowSource(
                        serverId = "srv-1",
                        items = kotlinx.coroutines.flow.MutableStateFlow(emptyList()),
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        subscriptions = null,
                        onOpenAgent = {},
                    ),
            )

        fun kirbyWorkerLine() =
            ThreadWorkerConversationUi(
                serverId = "srv-1",
                rows =
                    listOf(
                        ThreadWorkerConversationRow(
                            agentId = "a-1",
                            agentName = "Kirby",
                            named = true,
                            avatarWireValue = null,
                            worker = "w1",
                            parts =
                                WorkerLineParts(
                                    who = "Kirby",
                                    tail = "running tests",
                                    tone = WorkerLineTone.Default,
                                    scope = WorkerLineScope.Tail,
                                    urgency = 0L,
                                    heldMs = 0L,
                                ),
                        ),
                    ),
                line =
                    WorkerLineParts(
                        who = "Kirby",
                        tail = "running tests",
                        tone = WorkerLineTone.Default,
                        scope = WorkerLineScope.Tail,
                        urgency = 0L,
                        heldMs = 0L,
                    ),
                popoverTitle = "Workers",
            )

        val voltaNotInChannel =
            RaftPendingMentionActionItem(
                resolutionId = "res-volta",
                channelName = "proj-security",
                targetType = "agent",
                targetHandle = "Volta",
                availableActions = listOf("add", "notify_only"),
            )
    }
}

private fun assertNear(expected: Dp, actual: Dp, message: String) {
    assertTrue(abs(expected.value - actual.value) < 0.5f, "$message (expected $expected, was $actual)")
}

private fun assertSameBounds(expected: DpRect, actual: DpRect, message: String) {
    assertNear(expected.left, actual.left, message)
    assertNear(expected.top, actual.top, message)
    assertNear(expected.right, actual.right, message)
    assertNear(expected.bottom, actual.bottom, message)
}
