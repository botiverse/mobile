package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecContent
import build.raft.app.data.ActionCardSpecDisplayElement
import build.raft.app.data.ActionCardSpecElement
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.AgentMigrateBatchActionCardType
import build.raft.app.data.AgentMigrationBatchApi
import build.raft.app.data.AgentMigrationBatchCheck
import build.raft.app.data.AgentMigrationBatchItem
import build.raft.app.data.AgentMigrationBatchItemPrecheck
import build.raft.app.data.AgentMigrationBatchPrecheck
import build.raft.app.data.AgentMigrationBatchRefusal
import build.raft.app.data.AgentMigrationBatchResult
import build.raft.app.data.AgentMigrationBatchSummary
import build.raft.app.data.AgentMigrationBatchView
import build.raft.app.data.AppLocale
import build.raft.app.data.CardStack
import build.raft.app.data.CardStackDirection
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardBlockedReason
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.ThreadMigrateAgentBatchActionDialogContent
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ThreadMigrateAgentBatchUiTest {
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

    private fun batchCardSpec(): ActionCardSpecCard =
        ActionCardSpecCard(
            title = ActionCardSpecMsg(key = "actionCard.agentMigrateBatch.title", text = mapOf("en" to "Move 2 agents")),
            spec =
                ActionCardSpecTree(
                    root = "root",
                    elements =
                        mapOf<String, ActionCardSpecElement>(
                            "root" to CardStack(direction = CardStackDirection.Column, children = listOf("summary")),
                            "summary" to ActionCardSpecDisplayElement.Text(ActionCardSpecContent.Plain("Alpha and Beta to Alder")),
                        ),
                ),
            result =
                ActionCardSpecTree(
                    root = "root",
                    elements =
                        mapOf<String, ActionCardSpecElement>(
                            "root" to CardStack(direction = CardStackDirection.Column, children = listOf("progress")),
                            "progress" to ActionCardSpecDisplayElement.Text(ActionCardSpecContent.Plain("1 of 2 moved")),
                        ),
                ),
        )

    private fun pendingView(
        ok: Boolean = true,
        precheck: AgentMigrationBatchPrecheck? =
            AgentMigrationBatchPrecheck(
                ok = ok,
                checkedAt = "2026-11-30T11:55:00Z",
                items =
                    listOf(
                        AgentMigrationBatchItemPrecheck(
                            index = 0,
                            agentId = "agent-alpha",
                            sourceMachineId = "mac-old",
                            targetMachineId = "mac-new",
                            ok = ok,
                            checks =
                                listOf(
                                    AgentMigrationBatchCheck(check = "permission", status = "pass"),
                                    AgentMigrationBatchCheck(
                                        check = "target_online",
                                        status = if (ok) "pass" else "fail",
                                        message = if (ok) null else "Alder is offline.",
                                    ),
                                ),
                        ),
                    ),
            ),
    ): AgentMigrationBatchView =
        AgentMigrationBatchView(
            batch =
                AgentMigrationBatchSummary(
                    id = "batch-1",
                    state = "pending",
                    manifestSha256 = "sha256-abc",
                    expiresAt = "2026-12-01T12:00:00Z",
                    confirmedAt = null,
                ),
            items =
                listOf(
                    AgentMigrationBatchItem(
                        index = 0,
                        agentId = "agent-alpha",
                        sourceMachineId = "mac-old",
                        targetMachineId = "mac-new",
                        state = "pending",
                    ),
                ),
            precheck = precheck,
        )

    private fun runningView(
        itemStates: List<String> = listOf("running", "pending"),
    ): AgentMigrationBatchView =
        AgentMigrationBatchView(
            batch =
                AgentMigrationBatchSummary(
                    id = "batch-1",
                    state = "running",
                    manifestSha256 = "sha256-abc",
                    expiresAt = "2026-12-01T12:00:00Z",
                    confirmedAt = "2026-11-30T11:56:00Z",
                ),
            items =
                itemStates.mapIndexed { index, itemState ->
                    AgentMigrationBatchItem(
                        index = index,
                        agentId = if (index == 0) "agent-alpha" else "agent-beta-$index",
                        sourceMachineId = "mac-old",
                        targetMachineId = "mac-new",
                        state = itemState,
                    )
                },
            precheck = null,
        )

    private class FakeBatchApi(
        var currentView: AgentMigrationBatchView,
        var onConfirm: (String, String) -> AgentMigrationBatchResult<Unit> = { _, _ -> AgentMigrationBatchResult.Ok(Unit) },
        var onStop: (String) -> AgentMigrationBatchResult<Unit> = { AgentMigrationBatchResult.Ok(Unit) },
        var onWithdraw: (String) -> AgentMigrationBatchResult<Unit> = { AgentMigrationBatchResult.Ok(Unit) },
    ) : AgentMigrationBatchApi {
        val confirmedManifests = mutableListOf<String>()
        var stopCalls = 0
        var withdrawCalls = 0

        override suspend fun readBatch(batchId: String): AgentMigrationBatchResult<AgentMigrationBatchView> =
            AgentMigrationBatchResult.Ok(currentView)

        override suspend fun confirmBatch(batchId: String, manifestSha256: String): AgentMigrationBatchResult<Unit> {
            confirmedManifests += manifestSha256
            return onConfirm(batchId, manifestSha256)
        }

        override suspend fun stopBatch(batchId: String): AgentMigrationBatchResult<Unit> {
            stopCalls++
            return onStop(batchId)
        }

        override suspend fun withdrawBatch(batchId: String): AgentMigrationBatchResult<Unit> {
            withdrawCalls++
            return onWithdraw(batchId)
        }
    }

    @Test
    fun runningBatchCardStaysUnfoldedWithRunningStatusAndViewProgressButton() = runRobolectricComposeUiTest {
        var openedMessageId: String? = null
        val host =
            ThreadActionCardSpecHost(
                onOpenMigrateAgentBatch = { messageId, _ -> openedMessageId = messageId },
            )
        val runningCard =
            ThreadActionCard(
                type = AgentMigrateBatchActionCardType,
                state = "executed",
                batchId = "batch-1",
                resultBatchState = "running",
                executedByUserName = "Ada",
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(LocalThreadActionCardSpecHost provides host) {
                    ThreadActionCardSpecView(
                        messageId = "msg-1",
                        card = runningCard,
                        spec = batchCardSpec(),
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = "12:00",
                        onAction = {},
                    )
                }
            }
        }

        onNodeWithText("Running").assertExists()
        onNodeWithText("Done").assertDoesNotExist()
        onNodeWithText("Alpha and Beta to Alder").assertExists()
        onNodeWithTag("action-card-view-progress").assertExists().performClick()
        assertEquals("msg-1", openedMessageId)
    }

    @Test
    fun runningBatchCardHidesViewProgressForBlockedGuestViewer() = runRobolectricComposeUiTest {
        val host =
            ThreadActionCardSpecHost(
                evaluateCardAccess = { ThreadActionCardBlockedReason.Guest },
            )
        val runningCard =
            ThreadActionCard(
                type = AgentMigrateBatchActionCardType,
                state = "executed",
                batchId = "batch-1",
                resultBatchState = "running",
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(LocalThreadActionCardSpecHost provides host) {
                    ThreadActionCardSpecView(
                        messageId = "msg-1",
                        card = runningCard,
                        spec = batchCardSpec(),
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = "12:00",
                        onAction = {},
                    )
                }
            }
        }

        onNodeWithText("Running").assertExists()
        onNodeWithTag("action-card-view-progress").assertDoesNotExist()
    }

    @Test
    fun stoppedOnFailureAndCancelledBatchCardsShowOwnHeaderStatusAndFold() = runRobolectricComposeUiTest {
        val stoppedCard =
            ThreadActionCard(
                type = AgentMigrateBatchActionCardType,
                state = "executed",
                batchId = "batch-2",
                resultBatchState = "stopped_on_failure",
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadActionCardSpecView(
                    messageId = "msg-2",
                    card = stoppedCard,
                    spec = batchCardSpec(),
                    commitEnabled = true,
                    typedPending = false,
                    executedTimeLabel = "12:05",
                    onAction = {},
                )
            }
        }

        onNodeWithText("Stopped after a failure").assertExists()
        onNodeWithText("Done").assertDoesNotExist()
        onNodeWithText("Alpha and Beta to Alder").assertDoesNotExist()
        onNodeWithTag("action-card-view-progress").assertDoesNotExist()
    }

    // The status row: the state badge, its times and Refresh at its own icon-sm size beside them
    // (Jasper, #proj-mobile:38e3d243 B2; slock #18341). Verify / record as [RaftRobolectricScreenshot].
    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun pendingDialogScreenshot() =
        RaftRobolectricScreenshot.capture(
            "agent.migration.batch.pending",
            RaftAppAppearance.Light,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
            root = { activity -> org.robolectric.shadows.ShadowDialog.getLatestDialog()?.window?.decorView ?: activity.window.decorView },
        ) {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadMigrateAgentBatchActionDialogContent(
                    batchId = "batch-1",
                    revision = 1,
                    api = androidx.compose.runtime.remember { FakeBatchApi(currentView = pendingView(ok = true)) },
                    isAdminOrOwner = true,
                    resolveAgentName = { "Alpha" },
                    resolveComputerName = { if (it == "mac-old") "Birch" else "Alder" },
                    onDismiss = {},
                    formatTimestamp = { "12:00" },
                    nowMillis = { 1_764_500_000_000L },
                )
            }
        }

    @Test
    fun pendingDialogReadyConfirmsWithManifestHashAndTransitionsToRunningStop() = runRobolectricComposeUiTest {
        val api =
            FakeBatchApi(
                currentView = pendingView(ok = true),
            )
        api.onConfirm = { _, _ ->
            api.currentView = runningView()
            AgentMigrationBatchResult.Ok(Unit)
        }
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadMigrateAgentBatchActionDialogContent(
                    batchId = "batch-1",
                    revision = 1,
                    api = api,
                    isAdminOrOwner = true,
                    resolveAgentName = { "Alpha" },
                    resolveComputerName = { if (it == "mac-old") "Birch" else "Alder" },
                    onDismiss = {},
                    formatTimestamp = { "12:00" },
                    nowMillis = { 1_764_500_000_000L },
                )
            }
        }

        waitForIdle()
        onNodeWithText("Check and confirm the moves").assertExists()
        onNodeWithText("Waiting for confirmation").assertExists()
        onNodeWithText("Alpha").assertExists()
        onNodeWithText("Birch → Alder").assertExists()
        onNodeWithText("Ready to move").assertExists()
        onNodeWithTag("agent-migration-batch-refresh").assertExists().assertIsEnabled()
        onNodeWithTag("agent-migration-batch-withdraw").assertExists()
        onNodeWithText("Confirm 1 move").assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(listOf("sha256-abc"), api.confirmedManifests)
        onNodeWithText("Batch migration").assertExists()
        onNodeWithText("Running").assertExists()
        onNodeWithText("Stopping lets the move running now finish; nothing after it starts.").assertExists()
        onNodeWithText("Stop after this move").assertIsEnabled().performClick()
        waitForIdle()
        assertEquals(1, api.stopCalls)
    }

    @Test
    fun runningBatchOnLastMoveHidesStopButtonAndStopNote() = runRobolectricComposeUiTest {
        val api = FakeBatchApi(currentView = runningView(itemStates = listOf("succeeded", "running")))
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadMigrateAgentBatchActionDialogContent(
                    batchId = "batch-1",
                    revision = 1,
                    api = api,
                    isAdminOrOwner = true,
                    resolveAgentName = { if (it == "agent-alpha") "Alpha" else "Beta" },
                    resolveComputerName = { if (it == "mac-old") "Birch" else "Alder" },
                    onDismiss = {},
                    formatTimestamp = { "12:00" },
                    nowMillis = { 1_764_500_000_000L },
                )
            }
        }

        waitForIdle()
        onNodeWithText("Batch migration").assertExists()
        onNodeWithText("Running").assertExists()
        onNodeWithText("Moved").assertExists()
        onNodeWithText("Stop after this move").assertDoesNotExist()
        onNodeWithText("Stopping lets the move running now finish; nothing after it starts.").assertDoesNotExist()
    }

    @Test
    fun runningSingleMoveBatchWithNoQueuedMovesHidesStopButtonAndStopNote() = runRobolectricComposeUiTest {
        val api = FakeBatchApi(currentView = runningView(itemStates = listOf("running")))
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadMigrateAgentBatchActionDialogContent(
                    batchId = "batch-1",
                    revision = 1,
                    api = api,
                    isAdminOrOwner = true,
                    resolveAgentName = { "Alpha" },
                    resolveComputerName = { if (it == "mac-old") "Birch" else "Alder" },
                    onDismiss = {},
                    formatTimestamp = { "12:00" },
                    nowMillis = { 1_764_500_000_000L },
                )
            }
        }

        waitForIdle()
        onNodeWithText("Batch migration").assertExists()
        onNodeWithText("Running").assertExists()
        onNodeWithText("Stop after this move").assertDoesNotExist()
        onNodeWithText("Stopping lets the move running now finish; nothing after it starts.").assertDoesNotExist()
    }

    @Test
    fun blockedPendingDialogDisablesConfirmAndShowsFailureMessage() = runRobolectricComposeUiTest {
        val api = FakeBatchApi(currentView = pendingView(ok = false))
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadMigrateAgentBatchActionDialogContent(
                    batchId = "batch-1",
                    revision = 1,
                    api = api,
                    isAdminOrOwner = false,
                    resolveAgentName = { "Alpha" },
                    resolveComputerName = { if (it == "mac-old") "Birch" else "Alder" },
                    onDismiss = {},
                    formatTimestamp = { "12:00" },
                    nowMillis = { 1_764_500_000_000L },
                )
            }
        }

        waitForIdle()
        onNodeWithText("Can’t run").assertExists()
        onNodeWithText("Alder is offline.").assertExists()
        onNodeWithTag("agent-migration-batch-blocked").assertExists()
        onNodeWithText("Confirm 1 move").assertIsNotEnabled()
        onNodeWithTag("agent-migration-batch-withdraw").assertDoesNotExist()
    }

    @Test
    fun permissionDeniedRefusalMarksMoveNotAllowedAndWithdrawDismisses() = runRobolectricComposeUiTest {
        var dismissed = false
        val api =
            FakeBatchApi(
                currentView = pendingView(ok = true),
                onConfirm = { _, _ ->
                    AgentMigrationBatchResult.Refused(
                        AgentMigrationBatchRefusal.PermissionDenied(
                            message = "Only the agent creator can move Alpha.",
                            items = listOf(0),
                        ),
                    )
                },
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadMigrateAgentBatchActionDialogContent(
                    batchId = "batch-1",
                    revision = 1,
                    api = api,
                    isAdminOrOwner = true,
                    resolveAgentName = { "Alpha" },
                    resolveComputerName = { if (it == "mac-old") "Birch" else "Alder" },
                    onDismiss = { dismissed = true },
                    formatTimestamp = { "12:00" },
                    nowMillis = { 1_764_500_000_000L },
                )
            }
        }

        waitForIdle()
        onNodeWithText("Confirm 1 move").assertIsEnabled().performClick()
        waitForIdle()
        onNodeWithText("Not allowed for you").assertExists()
        onNodeWithText("Only the agent creator can move Alpha.").assertExists()
        onNodeWithText("Confirm 1 move").assertIsNotEnabled()

        onNodeWithTag("agent-migration-batch-withdraw").performClick()
        waitForIdle()
        assertEquals(1, api.withdrawCalls)
        assertTrue(dismissed)
    }

    @Test
    fun pendingDialogRendersWorkersRunningWarnCheckWithoutBlockingConfirm() = runRobolectricComposeUiTest {
        val warningLine =
            "1 Worker is running: w1 (#eng:#7). Moving ends it and cuts off its unfinished turn; work left in its directory and messages it had not finished go with the agent to the new Computer."
        val viewWithWarning =
            pendingView(
                ok = true,
                precheck =
                    AgentMigrationBatchPrecheck(
                        ok = true,
                        checkedAt = "2026-11-30T11:55:00Z",
                        items =
                            listOf(
                                AgentMigrationBatchItemPrecheck(
                                    index = 0,
                                    agentId = "agent-alpha",
                                    sourceMachineId = "mac-old",
                                    targetMachineId = "mac-new",
                                    ok = true,
                                    checks =
                                        listOf(
                                            AgentMigrationBatchCheck(check = "permission", status = "pass"),
                                            AgentMigrationBatchCheck(
                                                check = "workers_running",
                                                status = "warn",
                                                message = warningLine,
                                            ),
                                        ),
                                ),
                            ),
                    ),
            )
        val api = FakeBatchApi(currentView = viewWithWarning)
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadMigrateAgentBatchActionDialogContent(
                    batchId = "batch-1",
                    revision = 1,
                    api = api,
                    isAdminOrOwner = false,
                    resolveAgentName = { "Alpha" },
                    resolveComputerName = { if (it == "mac-old") "Birch" else "Alder" },
                    onDismiss = {},
                    formatTimestamp = { "12:00" },
                    nowMillis = { 1_764_500_000_000L },
                )
            }
        }

        waitForIdle()
        onNodeWithTag("agent-migration-batch-check-0-workers_running").assertExists()
        onNodeWithText("Running Workers · warning").assertExists()
        onNodeWithText(warningLine).assertExists()
        onNodeWithText("Confirm 1 move").assertIsEnabled()
    }
}
