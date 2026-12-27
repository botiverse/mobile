package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.TaskWireDto
import build.raft.app.data.TasksContent
import build.raft.app.data.TasksPresentationState
import build.raft.app.data.TasksUnassignedAssigneeFilterId
import build.raft.app.data.TasksUiState
import build.raft.app.data.TasksViewMode
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.summaryCounts
import build.raft.app.data.toTaskSummary
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.TaskSummary
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ConversationSideCard
import build.raft.app.thread.ConversationSideCardsCover
import build.raft.app.thread.ConversationSideCardsState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Channel Tasks one-Filter bottom sheet, active counts, chip row, mutual exclusion, and trailing
 * last-moved time (`botiverse/slock#20100`, `dm:@Noel:#2`).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ChannelTasksOneFilterUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        val store = InMemoryRaftKeyValueStore()
        RaftSharedKeyValueStoreProvider.installAppScopeFactory(RaftLocalPreferenceStore.KuiklyNamespace) { store }
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
        RaftSharedKeyValueStoreProvider.clearAppScopeFactoryForTests()
    }

    @Test
    fun phoneTitleLineActiveCountsAndSingleFilterButtonReplaceSeparatePeopleButtons() = runRobolectricComposeUiTest {
        setContent {
            ChannelTasksCoverHost(tasks = billingTasks(), people = billingPeople())
        }
        waitForIdle()

        // Title line carries Tasks, Board/List icon switch, and + New task.
        onNodeWithText("Tasks").assertIsDisplayed()
        onNodeWithTag(SharedTasksToolbarTags.View).assertIsDisplayed()
        onNodeWithTag("${SharedTasksToolbarTags.View}-board").assertIsDisplayed()
        onNodeWithTag("${SharedTasksToolbarTags.View}-list").assertIsDisplayed()
        onNodeWithTag(SharedTasksToolbarTags.NewTask).assertIsDisplayed()

        // Scope shows active counts only (6 active: 4 In progress + 2 Todo; Backlog & Done excluded; 1 For me).
        onNodeWithTag(ChannelTasksFilterTags.ScopeAll).assertIsSelected().assertTextContains("All").assertTextContains("6")
        onNodeWithTag(ChannelTasksFilterTags.ScopeForMe).assertIsNotSelected().assertTextContains("For me").assertTextContains("1")

        // Single Filter button replaces the separate Creator and Assignee buttons, and no chip row renders initially.
        onNodeWithTag(ChannelTasksFilterTags.FilterButton).assertIsDisplayed()
        onNodeWithTag(SharedTasksToolbarTags.Creator).assertDoesNotExist()
        onNodeWithTag(SharedTasksToolbarTags.Assignee).assertDoesNotExist()
        onNodeWithTag(ChannelTasksFilterTags.ChipsRow).assertDoesNotExist()

        // Channel Tasks list puts In progress above Todo (raft-design tasks.md "Tasks beside a conversation").
        val inProgressHeaderTop = onNodeWithText("In progress", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        val todoHeaderTop = onNodeWithText("Todo", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertTrue(inProgressHeaderTop < todoHeaderTop, "Expected In progress ($inProgressHeaderTop) above Todo ($todoHeaderTop)")
    }

    @Test
    fun phoneBottomSheetDrillDownSearchToggleChipRemovalAndClearAll() = runRobolectricComposeUiTest {
        setContent {
            ChannelTasksCoverHost(tasks = billingTasks(), people = billingPeople())
        }
        waitForIdle()

        // Tap Filter -> bottom sheet opens at root with Assignee, Creator, and Done.
        onNodeWithTag(ChannelTasksFilterTags.FilterButton).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.SheetSurface).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.FieldAssignee).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.FieldCreator).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.SheetDone).assertIsDisplayed()

        // Drill into Assignee -> shows Unassigned, Builder, Cindy; leaves out "Assigned to me" and viewer "Alex".
        onNodeWithTag(ChannelTasksFilterTags.FieldAssignee).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.SheetBack).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.SheetSearch).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Assignee, TasksUnassignedAssigneeFilterId)).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Assignee, "agent:builder")).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Assignee, "agent:cindy")).assertIsDisplayed()
        onNodeWithText("Assigned to me").assertDoesNotExist()
        onNodeWithText("Alex").assertDoesNotExist()

        // Search narrows to Cindy, toggle Cindy, tap Done -> sheet closes and chip row appears.
        onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(ChannelTasksFilterTags.SheetSearch))).performTextInput("Cin")
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Assignee, "agent:cindy")).assertIsDisplayed().performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Assignee, "agent:builder")).assertDoesNotExist()

        onNodeWithTag(ChannelTasksFilterTags.SheetDone).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.SheetSurface).assertDoesNotExist()

        // Chip row shows "Assignee: Cindy", Clear all is present, counts stay 6 / 1, and list narrows to #31 & #24.
        onNodeWithTag(ChannelTasksFilterTags.ChipsRow).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.ChipAssignee).assertIsDisplayed()
        onNode(hasText("Assignee: Cindy") and hasAnyAncestor(hasTestTag(ChannelTasksFilterTags.ChipAssignee))).assertIsDisplayed()
        onNodeWithTag(SharedTasksToolbarTags.Clear).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.ScopeAll).assertTextContains("6")
        onNodeWithTag(ChannelTasksFilterTags.ScopeForMe).assertTextContains("1")
        onNodeWithText("Export the invoice as PDF").assertIsDisplayed()
        onNodeWithText("Retry a failed card payment before the plan lapses").assertIsDisplayed()
        onNodeWithText("Email receipts").assertDoesNotExist()

        // Individual chip × removes Assignee and hides the chip row.
        onNodeWithContentDescription("Clear Assignee").performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.ChipsRow).assertDoesNotExist()
        onNodeWithText("Email receipts").assertIsDisplayed()

        // Multi-filter (Assignee + Creator) -> Clear all clears both chips.
        onNodeWithTag(ChannelTasksFilterTags.FilterButton).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.FieldAssignee).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Assignee, "agent:cindy")).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.SheetBack).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.FieldCreator).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Creator, "user:u-me"))
            .assertIsDisplayed()
            .assertTextContains("Created by me")
            .performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.SheetDone).performClick()
        waitForIdle()

        onNodeWithTag(ChannelTasksFilterTags.ChipAssignee).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.ChipCreator).assertIsDisplayed()
        onNode(hasText("Creator: Created by me") and hasAnyAncestor(hasTestTag(ChannelTasksFilterTags.ChipCreator))).assertIsDisplayed()

        onNodeWithTag(SharedTasksToolbarTags.Clear).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.ChipsRow).assertDoesNotExist()
    }

    @Test
    fun forMeAndAssigneeExcludeEachOtherWhilePreservingCreator() = runRobolectricComposeUiTest {
        val tasks =
            listOf(
                channelTask(1, "Cindy owns, viewer created", "in_progress", 0L, assignee = cindy, creator = viewer),
                channelTask(2, "Viewer owns, Cindy created", "in_progress", 5 * MINUTE, assignee = viewer, creator = cindy),
                channelTask(3, "Unassigned, Builder created", "todo", 2 * HOUR, assignee = null, creator = builder),
                channelTask(4, "Builder owns, Cindy created", "todo", 3 * HOUR, assignee = builder, creator = cindy),
            )
        setContent {
            ChannelTasksCoverHost(tasks = tasks, people = billingPeople())
        }
        waitForIdle()

        // Pick Creator: Cindy + Assignee: Unassigned -> empty filtered list.
        onNodeWithTag(ChannelTasksFilterTags.FilterButton).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.FieldCreator).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Creator, "agent:cindy")).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.SheetBack).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.FieldAssignee).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Assignee, TasksUnassignedAssigneeFilterId)).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.SheetDone).performClick()
        waitForIdle()

        onNodeWithTag(ChannelTasksFilterTags.ChipAssignee).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.ChipCreator).assertIsDisplayed()
        onNodeWithText("No tasks match this filter").assertIsDisplayed()

        // Tap For me -> clears Assignee chip, preserves Creator: Cindy, lists only task #2.
        onNodeWithTag(ChannelTasksFilterTags.ScopeForMe).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.ScopeForMe).assertIsSelected()
        onNodeWithTag(ChannelTasksFilterTags.ChipAssignee).assertDoesNotExist()
        onNodeWithTag(ChannelTasksFilterTags.ChipCreator).assertIsDisplayed()
        onNodeWithText("Viewer owns, Cindy created").assertIsDisplayed()
        onNodeWithText("Builder owns, Cindy created").assertDoesNotExist()

        // Tap All -> Assignee does not return; both Cindy-created tasks (#2 and #4) show.
        onNodeWithTag(ChannelTasksFilterTags.ScopeAll).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.ChipAssignee).assertDoesNotExist()
        onNodeWithText("Viewer owns, Cindy created").assertIsDisplayed()
        onNodeWithText("Builder owns, Cindy created").assertIsDisplayed()

        // Return to For me, then open Filter and choose Assignee: Builder -> flips back to All, keeps Creator: Cindy.
        onNodeWithTag(ChannelTasksFilterTags.ScopeForMe).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.FilterButton).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.FieldAssignee).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Assignee, "agent:builder")).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.SheetDone).performClick()
        waitForIdle()

        onNodeWithTag(ChannelTasksFilterTags.ScopeAll).assertIsSelected()
        onNodeWithTag(ChannelTasksFilterTags.ChipAssignee).assertIsDisplayed()
        onNode(hasText("Assignee: Builder") and hasAnyAncestor(hasTestTag(ChannelTasksFilterTags.ChipAssignee))).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.ChipCreator).assertIsDisplayed()
        onNode(hasText("Creator: Cindy") and hasAnyAncestor(hasTestTag(ChannelTasksFilterTags.ChipCreator))).assertIsDisplayed()
        onNodeWithText("Builder owns, Cindy created").assertIsDisplayed()
        onNodeWithText("Viewer owns, Cindy created").assertDoesNotExist()
    }

    @Test
    fun channelListRowsShowTrailingLastMovedTimeWithStaleSemanticsAndNoChevron() = runRobolectricComposeUiTest {
        val tasks = billingTasks()
        setContent {
            ChannelTasksCoverHost(tasks = tasks, people = billingPeople())
        }
        waitForIdle()

        // Chevron is replaced by trailing compact last-moved time on every channel row.
        onAllNodesWithTag(SharedTasksCompactRowTags.Chevron, useUnmergedTree = true).assertCountEquals(0)

        // Compact times omit "ago" on screen ("now", "48m", "4d", "1d", "3h", "12d").
        onAllNodes(hasTestTag(SharedTasksCompactRowTags.Time) and hasText("now"), useUnmergedTree = true).assertCountEquals(1)
        onAllNodes(hasTestTag(SharedTasksCompactRowTags.Time) and hasText("48m"), useUnmergedTree = true).assertCountEquals(1)
        onAllNodes(hasTestTag(SharedTasksCompactRowTags.Time) and hasText("4d"), useUnmergedTree = true).assertCountEquals(1)
        onAllNodes(hasTestTag(SharedTasksCompactRowTags.Time) and hasText("12d"), useUnmergedTree = true).assertCountEquals(1)

        // Open tasks untouched for > 3 days (#24 at 4d In progress, #32 at 12d Todo) carry stale semantics;
        // fresh tasks (#28 at 48m) and terminal/backlog tasks (#12 Backlog at 30d, #9 Done at 6d) are not stale.
        onAllNodes(
            hasTestTag(SharedTasksCompactRowTags.Time) and hasContentDescription("4d ago no update for 3 days"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        onAllNodes(
            hasTestTag(SharedTasksCompactRowTags.Time) and hasContentDescription("12d ago no update for 3 days"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        onAllNodes(
            hasTestTag(SharedTasksCompactRowTags.Time) and hasContentDescription("48m ago"),
            useUnmergedTree = true,
        ).assertCountEquals(1)

        val staleByTaskNumber = tasks.associate { it.taskNumber to it.isTasksCompactStale(BillingTimeContext) }
        assertEquals(true, staleByTaskNumber[24], "4d In progress task is stale (amber)")
        assertEquals(true, staleByTaskNumber[32], "12d Todo task is stale (amber)")
        assertEquals(false, staleByTaskNumber[28], "48m In progress task is fresh")
        assertEquals(false, staleByTaskNumber[19], "1d In progress task is fresh")
        assertEquals(false, staleByTaskNumber[12], "30d Backlog task is never stale")
        assertEquals(false, staleByTaskNumber[9], "6d Done task is never stale")
    }

    @Test
    @Config(qualifiers = "w1280dp-h900dp-xxhdpi")
    fun widePopoverSupportsRootCrossFieldSearchAndFieldDrillIn() = runRobolectricComposeUiTest {
        setContent {
            ChannelTasksCoverHost(tasks = billingTasks(), people = billingPeople())
        }
        waitForIdle()

        onNodeWithTag(ChannelTasksFilterTags.FilterButton).performClick()
        waitForIdle()

        // Wide uses the anchored popover (no bottom sheet surface).
        onNodeWithTag(ChannelTasksFilterTags.SheetSurface).assertDoesNotExist()
        onNodeWithTag(ChannelTasksFilterTags.PopoverSearch).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.FieldAssignee).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.FieldCreator).assertIsDisplayed()

        // Root search matches across both Assignee and Creator fields ("Assignee: Cindy").
        onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(ChannelTasksFilterTags.PopoverSearch))).performTextInput("Cindy")
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Assignee, "agent:cindy"))
            .assertTextContains("Assignee: Cindy")
            .performClick()
        waitForIdle()

        onNodeWithTag(ChannelTasksFilterTags.ChipAssignee).assertIsDisplayed()
        onNode(hasText("Assignee: Cindy") and hasAnyAncestor(hasTestTag(ChannelTasksFilterTags.ChipAssignee))).assertIsDisplayed()
    }

    @Composable
    private fun ChannelTasksCoverHost(
        tasks: List<TaskSummary>,
        people: List<MemberProfile>,
    ) {
        val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
        val openTasksCard = remember { ConversationSideCardsState().withOpen(ConversationSideCard.Tasks, true) }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme {
                Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                    ConversationSideCardsCover(
                        cards = openTasksCard,
                        onPick = {},
                        onBack = null,
                        onSwipeClose = {},
                        tasksContent = {
                            SharedTasksPanel(
                                state =
                                    TasksUiState(
                                        loadState = ScreenLoadState.Content(TasksContent(summaryCounts = tasks.summaryCounts(), tasks = tasks)),
                                    ),
                                showHeader = false,
                                showChannelFilter = false,
                                createTasksChannelId = ChannelId("ch-billing"),
                                viewerUserId = "u-me",
                                identityOptions = people,
                                timeContext = BillingTimeContext,
                                initialPresentationOverride = TasksPresentationState.Default.copy(selectedMode = TasksViewMode.List),
                                onIntent = {},
                            )
                        },
                        filesContent = {},
                    )
                }
            }
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60L * MINUTE
        const val DAY = 24L * HOUR
        const val NOW_MILLIS = 1_798_369_200_000L // 2026-12-27T11:00:00Z

        val BillingTimeContext =
            RaftTimeContext(
                localOffsetMinutes = 0,
                todayEpochDay = raftEpochDayForDate(2026, 12, 27),
                nowEpochMillis = NOW_MILLIS,
            )

        val viewer = MemberProfile(MemberId("u-me"), "Alex", "alex", MemberKind.Human, presence = Presence.Active)
        val cindy = MemberProfile(MemberId("cindy"), "Cindy", "cindy", MemberKind.Agent, presence = Presence.Active)
        val builder = MemberProfile(MemberId("builder"), "Builder", "builder", MemberKind.Agent, presence = Presence.Active)

        fun billingPeople(): List<MemberProfile> = listOf(viewer, cindy, builder)

        fun billingTasks(): List<TaskSummary> =
            listOf(
                channelTask(31, "Export the invoice as PDF", "in_progress", 0L, assignee = cindy, creator = viewer, replies = 12),
                channelTask(28, "Billing page: empty state", "in_progress", 48 * MINUTE, assignee = builder, creator = viewer, replies = 4),
                channelTask(24, "Retry a failed card payment before the plan lapses", "in_progress", 4 * DAY, assignee = cindy, creator = viewer, replies = 9),
                channelTask(19, "Which currencies do we launch with?", "in_progress", DAY, assignee = viewer, creator = viewer, replies = 6),
                channelTask(33, "Email receipts", "todo", 3 * HOUR, assignee = builder, creator = viewer, replies = 0),
                channelTask(32, "Tax lines on the invoice", "todo", 12 * DAY, assignee = null, creator = viewer, replies = 0),
                channelTask(12, "Yearly plans", "backlog", 30 * DAY, assignee = null, creator = viewer, replies = 2),
                channelTask(9, "Move to the new invoice numbers", "done", 6 * DAY, assignee = builder, creator = viewer, replies = 3),
            )

        fun channelTask(
            number: Int,
            title: String,
            status: String,
            movedAgoMillis: Long,
            assignee: MemberProfile?,
            creator: MemberProfile,
            replies: Int = 0,
        ): TaskSummary {
            val activityIso = kotlin.time.Instant.fromEpochMilliseconds(NOW_MILLIS - movedAgoMillis).toString()
            return TaskWireDto(
                id = "billing-task-$number",
                messageId = "msg-billing-$number",
                channelId = "ch-billing",
                channelName = "billing",
                channelType = "channel",
                taskNumber = number,
                title = title,
                status = status,
                createdByType = if (creator.kind == MemberKind.Agent) "agent" else "user",
                createdById = creator.id.value,
                createdByName = creator.displayName,
                claimedByType = assignee?.let { if (it.kind == MemberKind.Agent) "agent" else "user" },
                claimedById = assignee?.id?.value,
                claimedByName = assignee?.displayName,
                conversationChannelId = if (replies > 0) "conv-billing-$number" else null,
                conversationReplyCount = replies,
                createdAt = "2026-11-01T09:00:00Z",
                updatedAt = activityIso,
                activityAt = activityIso,
            ).toTaskSummary(diagnostics = {}) ?: error("fixture task #$number must map")
        }
    }
}
