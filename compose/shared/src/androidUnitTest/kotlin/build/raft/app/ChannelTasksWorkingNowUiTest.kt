package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ChannelTasksScope
import build.raft.app.data.ChannelWorkingNowChannelState
import build.raft.app.data.ChannelWorkingPlace
import build.raft.app.data.ChannelWorkingRow
import build.raft.app.data.EmptyReason
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.TaskWireDto
import build.raft.app.data.TasksContent
import build.raft.app.data.TasksPresentationState
import build.raft.app.data.TasksUiState
import build.raft.app.data.TasksViewMode
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.summaryCounts
import build.raft.app.data.toTaskSummary
import build.raft.app.model.AgentStatus
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ConversationSideCard
import build.raft.app.thread.ConversationSideCardsCover
import build.raft.app.thread.ConversationSideCardsState
import kotlinx.coroutines.flow.flowOf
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
 * Channel Tasks **Working** tab UI behavior tests (`channel_working_now_v0`, `#wg-task-v2:#47`,
 * `botiverse/slock#20276`).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ChannelTasksWorkingNowUiTest {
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
    fun flagOffHidesWorkingSegmentAndCoercesSelectedWorkingToAll() = runRobolectricComposeUiTest {
        setContent {
            WorkingCoverHost(
                workingEnabled = false,
                workingState = ChannelWorkingNowChannelState(rows = sampleWorkingRows()),
                initialScope = ChannelTasksScope.Working,
            )
        }
        waitForIdle()

        onNodeWithTag(ChannelTasksFilterTags.ScopeWorking).assertDoesNotExist()
        onNode(
            hasTestTag(ChannelTasksFilterTags.Scope) and
                hasContentDescription("Show all tasks or only tasks assigned to you"),
        ).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.ScopeAll).assertIsSelected()
        onNodeWithTag(ChannelTasksFilterTags.FilterButton).assertIsDisplayed()
        onNodeWithText("Export the invoice as PDF").assertIsDisplayed()
    }

    @Test
    fun flagOnShowsWorkingCountHidesFilterOnWorkingRendersRowsAndFiresTapCallbacks() = runRobolectricComposeUiTest {
        val openedTasks = mutableListOf<Pair<String, TaskSummary?>>()
        val openedThreads = mutableListOf<String>()

        setContent {
            WorkingCoverHost(
                workingEnabled = true,
                workingState = ChannelWorkingNowChannelState(rows = sampleWorkingRows()),
                initialScope = ChannelTasksScope.All,
                selectedAssignees = setOf("agent:cindy"),
                onOpenWorkingTask = { taskId, task -> openedTasks += taskId to task },
                onOpenWorkingThread = { parentMessageId -> openedThreads += parentMessageId },
            )
        }
        waitForIdle()

        // Flag ON: All, For me, Working 2, updated scope a11y, Filter + Chips visible on All.
        onNode(
            hasTestTag(ChannelTasksFilterTags.Scope) and
                hasContentDescription("Show all tasks, only tasks assigned to you, or what agents are working on now"),
        ).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.ScopeWorking)
            .assertIsDisplayed()
            .assertTextContains("Working")
            .assertTextContains("2")
        onNodeWithTag(ChannelTasksFilterTags.FilterButton).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.ChipsRow).assertIsDisplayed()

        // Switch to Working -> hides Filter button AND hides Chips row, shows flat list (no status headings).
        onNodeWithTag(ChannelTasksFilterTags.ScopeWorking).performClick()
        waitForIdle()

        onNodeWithTag(ChannelTasksFilterTags.ScopeWorking).assertIsSelected()
        onNodeWithTag(ChannelTasksFilterTags.FilterButton).assertDoesNotExist()
        onNodeWithTag(ChannelTasksFilterTags.ChipsRow).assertDoesNotExist()
        onNodeWithTag(ChannelWorkingNowTags.List).assertIsDisplayed()
        onAllNodesWithTag(ChannelWorkingNowTags.Row).assertCountEquals(2)
        onNodeWithText("In progress").assertDoesNotExist()
        onNodeWithText("Todo").assertDoesNotExist()

        // Row 1: #31 Export the invoice as PDF | Cindy | 12m (a11y "12m ago").
        onNodeWithText("#31", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Export the invoice as PDF", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Cindy", useUnmergedTree = true).assertIsDisplayed()
        onNode(
            hasTestTag(ChannelWorkingNowTags.Time) and hasText("12m") and hasContentDescription("12m ago"),
            useUnmergedTree = true,
        ).assertIsDisplayed()

        // Row 2: Thread icon + markdown-stripped preview | Builder | 3m (a11y "3m ago").
        onNodeWithText("Why did two refunds fail last night?", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Builder", useUnmergedTree = true).assertIsDisplayed()
        onNode(
            hasTestTag(ChannelWorkingNowTags.Time) and hasText("3m") and hasContentDescription("3m ago"),
            useUnmergedTree = true,
        ).assertIsDisplayed()

        // Tapping each row dispatches the matching task / thread open callback.
        onAllNodesWithTag(ChannelWorkingNowTags.Row)[0].performClick()
        onAllNodesWithTag(ChannelWorkingNowTags.Row)[1].performClick()
        waitForIdle()

        assertEquals(1, openedTasks.size)
        assertEquals("billing-task-31", openedTasks[0].first)
        assertEquals(31, openedTasks[0].second?.taskNumber)
        assertEquals(listOf("msg-refunds"), openedThreads)
    }

    @Test
    fun unloadedTaskAndUntitledThreadUseLocalizedFallbacks() = runRobolectricComposeUiTest {
        val rows =
            listOf(
                ChannelWorkingRow(
                    agentId = cindy.id.value,
                    since = isoMinutesAgo(5),
                    place = ChannelWorkingPlace.Task("unloaded-task-id"),
                ),
                ChannelWorkingRow(
                    agentId = builder.id.value,
                    since = isoMinutesAgo(1),
                    place = ChannelWorkingPlace.Thread("msg-hidden", title = null),
                ),
            )
        setContent {
            WorkingCoverHost(
                workingEnabled = true,
                workingState = ChannelWorkingNowChannelState(rows = rows),
                initialScope = ChannelTasksScope.Working,
            )
        }
        waitForIdle()

        onNodeWithText("Task", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Thread", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun emptyAndFirstReadErrorStatesRenderExpectedCopyWithoutFilter() = runRobolectricComposeUiTest {
        setContent {
            WorkingCoverHost(
                workingEnabled = true,
                workingState = ChannelWorkingNowChannelState(rows = emptyList()),
                initialScope = ChannelTasksScope.Working,
            )
        }
        waitForIdle()

        onNodeWithTag(ChannelTasksFilterTags.FilterButton).assertDoesNotExist()
        onNodeWithTag(ChannelWorkingNowTags.Empty).assertIsDisplayed()
        onNodeWithText("No agent is working here right now").assertIsDisplayed()
    }

    @Test
    fun firstReadFailureShowsErrorStateWithoutFilter() = runRobolectricComposeUiTest {
        setContent {
            WorkingCoverHost(
                workingEnabled = true,
                workingState = ChannelWorkingNowChannelState(rows = null, failed = true),
                initialScope = ChannelTasksScope.Working,
            )
        }
        waitForIdle()

        onNodeWithTag(ChannelTasksFilterTags.FilterButton).assertDoesNotExist()
        onNodeWithTag(ChannelWorkingNowTags.Error).assertIsDisplayed()
        onNodeWithText("Couldn't load what agents are working on").assertIsDisplayed()
    }

    @Test
    fun subsequentFailureKeepsPreviouslyLoadedRows() = runRobolectricComposeUiTest {
        setContent {
            WorkingCoverHost(
                workingEnabled = true,
                workingState = ChannelWorkingNowChannelState(rows = sampleWorkingRows(), failed = true),
                initialScope = ChannelTasksScope.Working,
            )
        }
        waitForIdle()

        onNodeWithTag(ChannelWorkingNowTags.Error).assertDoesNotExist()
        onNodeWithTag(ChannelWorkingNowTags.List).assertIsDisplayed()
        onAllNodesWithTag(ChannelWorkingNowTags.Row).assertCountEquals(2)
    }

    @Test
    fun workingHidesBoardListSwitchAndRestoresBoardViewOnReturn() = runRobolectricComposeUiTest {
        setContent {
            WorkingCoverHost(
                workingEnabled = true,
                workingState = ChannelWorkingNowChannelState(rows = sampleWorkingRows()),
                initialScope = ChannelTasksScope.All,
                initialMode = TasksViewMode.Board,
            )
        }
        waitForIdle()

        // Starts in Board view with the Board / List switch visible.
        // `iconsOnly` segments place the testTag on the outer tooltip wrapper and `.selectable(...)`
        // on the inner sticker node, so assert selection on the selectable descendant as well as
        // verifying the rendered Board column itself.
        val boardOption = hasAnyAncestor(hasTestTag("${SharedTasksToolbarTags.View}-board")) and isSelectable()
        val listOption = hasAnyAncestor(hasTestTag("${SharedTasksToolbarTags.View}-list")) and isSelectable()

        onNodeWithTag(SharedTasksToolbarTags.View).assertIsDisplayed()
        onNode(boardOption).assertIsSelected()
        onNode(listOption).assertIsNotSelected()
        onNodeWithTag(SharedTasksBoardTags.columnSlot(TaskStatus.Backlog)).assertIsDisplayed()

        // Selecting Working hides the Board / List switch and shows the flat Working list.
        onNodeWithTag(ChannelTasksFilterTags.ScopeWorking).performClick()
        waitForIdle()

        onNodeWithTag(SharedTasksToolbarTags.View).assertDoesNotExist()
        onNodeWithTag(SharedTasksToolbarTags.NewTask).assertIsDisplayed()
        onNodeWithTag(SharedTasksBoardTags.columnSlot(TaskStatus.Backlog)).assertDoesNotExist()
        onNodeWithTag(ChannelWorkingNowTags.List).assertIsDisplayed()

        // Returning to All restores the Board / List switch with Board still selected.
        onNodeWithTag(ChannelTasksFilterTags.ScopeAll).performClick()
        waitForIdle()

        onNodeWithTag(SharedTasksToolbarTags.View).assertIsDisplayed()
        onNode(boardOption).assertIsSelected()
        onNode(listOption).assertIsNotSelected()
        onNodeWithTag(SharedTasksBoardTags.columnSlot(TaskStatus.Backlog)).assertIsDisplayed()

        // Round-tripping through Working to For me also preserves Board.
        onNodeWithTag(ChannelTasksFilterTags.ScopeWorking).performClick()
        waitForIdle()
        onNodeWithTag(SharedTasksToolbarTags.View).assertDoesNotExist()
        onNodeWithTag(SharedTasksBoardTags.columnSlot(TaskStatus.Backlog)).assertDoesNotExist()

        onNodeWithTag(ChannelTasksFilterTags.ScopeForMe).performClick()
        waitForIdle()
        onNodeWithTag(SharedTasksToolbarTags.View).assertIsDisplayed()
        onNode(boardOption).assertIsSelected()
        onNode(listOption).assertIsNotSelected()
        onNodeWithTag(SharedTasksBoardTags.columnSlot(TaskStatus.Backlog)).assertIsDisplayed()
    }

    @Test
    fun emptyToContentTransitionPreservesWorkingScope() = runRobolectricComposeUiTest {
        var loadState by mutableStateOf<ScreenLoadState<TasksContent>>(ScreenLoadState.Empty(EmptyReason.NoTasks))
        setContent {
            WorkingCoverHost(
                workingEnabled = true,
                workingState = ChannelWorkingNowChannelState(rows = sampleWorkingRows()),
                initialScope = ChannelTasksScope.All,
                loadStateOverride = loadState,
            )
        }
        waitForIdle()

        // Start in a zero-task channel, switch to Working.
        onNodeWithTag(ChannelTasksFilterTags.ScopeWorking).performClick()
        waitForIdle()
        onNodeWithTag(ChannelTasksFilterTags.ScopeWorking).assertIsSelected()
        onNodeWithTag(ChannelWorkingNowTags.List).assertIsDisplayed()

        // CatchUp populates the channel's first tasks (Empty -> Content): Working must remain selected.
        val tasks = billingTasks()
        loadState = ScreenLoadState.Content(TasksContent(summaryCounts = tasks.summaryCounts(), tasks = tasks))
        waitForIdle()

        onNodeWithTag(ChannelTasksFilterTags.ScopeWorking).assertIsSelected()
        onNodeWithTag(ChannelWorkingNowTags.List).assertIsDisplayed()
        onNodeWithTag(ChannelTasksFilterTags.FilterButton).assertDoesNotExist()
        onNodeWithTag(SharedTasksToolbarTags.View).assertDoesNotExist()
    }

    @Composable
    private fun WorkingCoverHost(
        workingEnabled: Boolean,
        workingState: ChannelWorkingNowChannelState,
        initialScope: ChannelTasksScope,
        initialMode: TasksViewMode = TasksViewMode.List,
        selectedAssignees: Set<String> = emptySet(),
        loadStateOverride: ScreenLoadState<TasksContent>? = null,
        onOpenWorkingTask: ((String, TaskSummary?) -> Unit)? = null,
        onOpenWorkingThread: ((String) -> Unit)? = null,
    ) {
        val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
        val openTasksCard = remember { ConversationSideCardsState().withOpen(ConversationSideCard.Tasks, true) }
        val tasks = remember { billingTasks() }
        val people = remember { listOf(viewer, cindy, builder) }
        val workingDotResolver: RaftAgentStatusResolver =
            remember {
                { _ ->
                    flowOf(
                        RaftAgentStatusIndicatorState(
                            status = AgentStatus.Working,
                            color = raftAgentManagedStatusColor(AgentStatus.Working, Presence.Active),
                            label = "Working",
                            external = false,
                        ),
                    )
                }
            }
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
                                        loadState =
                                            loadStateOverride
                                                ?: ScreenLoadState.Content(TasksContent(summaryCounts = tasks.summaryCounts(), tasks = tasks)),
                                    ),
                                showHeader = false,
                                showChannelFilter = false,
                                createTasksChannelId = ChannelId("ch-billing"),
                                viewerUserId = viewer.id.value,
                                identityOptions = people,
                                timeContext = BillingTimeContext,
                                initialPresentationOverride =
                                    TasksPresentationState.Default.copy(
                                        selectedMode = initialMode,
                                        channelScope = initialScope,
                                        selectedAssigneeIds = selectedAssignees,
                                    ),
                                channelWorkingNowEnabled = workingEnabled,
                                channelWorkingNowState = workingState,
                                onOpenWorkingTask = onOpenWorkingTask,
                                onOpenWorkingThread = onOpenWorkingThread,
                                agentStatusResolver = workingDotResolver,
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

        fun isoMinutesAgo(minutes: Long): String =
            kotlin.time.Instant.fromEpochMilliseconds(NOW_MILLIS - minutes * MINUTE).toString()

        fun sampleWorkingRows(): List<ChannelWorkingRow> =
            listOf(
                ChannelWorkingRow(
                    agentId = cindy.id.value,
                    since = isoMinutesAgo(12),
                    place = ChannelWorkingPlace.Task("billing-task-31"),
                ),
                ChannelWorkingRow(
                    agentId = builder.id.value,
                    since = isoMinutesAgo(3),
                    place = ChannelWorkingPlace.Thread("msg-refunds", title = "Why did **two** refunds fail last night?"),
                ),
            )

        fun billingTasks(): List<TaskSummary> =
            listOf(
                channelTask(31, "Export the invoice as PDF", "in_progress", 0L, assignee = cindy, replies = 12),
                channelTask(28, "Billing page: empty state", "in_progress", 48 * MINUTE, assignee = builder, replies = 4),
                channelTask(24, "Retry a failed card payment before the plan lapses", "in_progress", 4 * DAY, assignee = cindy, replies = 9),
                channelTask(19, "Which currencies do we launch with?", "in_progress", DAY, assignee = viewer, replies = 6),
                channelTask(33, "Email receipts", "todo", 3 * HOUR, assignee = builder, replies = 0),
                channelTask(32, "Tax lines on the invoice", "todo", 12 * DAY, assignee = null, replies = 0),
            )

        fun channelTask(
            number: Int,
            title: String,
            status: String,
            movedAgoMillis: Long,
            assignee: MemberProfile?,
            replies: Int,
        ): TaskSummary {
            val activityIso = kotlin.time.Instant.fromEpochMilliseconds(NOW_MILLIS - movedAgoMillis).toString()
            return TaskWireDto(
                id = "billing-task-$number",
                messageId = "msg-billing-task-$number",
                channelId = "ch-billing",
                channelName = "billing",
                channelType = "channel",
                taskNumber = number,
                title = title,
                status = status,
                createdByType = "user",
                createdById = viewer.id.value,
                createdByName = viewer.displayName,
                claimedByType = assignee?.let { if (it.kind == MemberKind.Agent) "agent" else "user" },
                claimedById = assignee?.id?.value,
                claimedByName = assignee?.displayName,
                conversationChannelId = if (replies > 0) "conv-billing-task-$number" else null,
                conversationReplyCount = replies,
                createdAt = "2026-11-01T09:00:00Z",
                updatedAt = activityIso,
                activityAt = activityIso,
            ).toTaskSummary(diagnostics = {}) ?: error("fixture task #$number must map")
        }
    }
}
