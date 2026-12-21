package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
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
import build.raft.app.data.ServerTaskCounts
import build.raft.app.data.TaskWireDto
import build.raft.app.data.TasksContent
import build.raft.app.data.TasksLaneState
import build.raft.app.data.TasksPageQuery
import build.raft.app.data.TasksPageScope
import build.raft.app.data.TasksPresentationState
import build.raft.app.data.TasksQueryState
import build.raft.app.data.TasksUiState
import build.raft.app.data.TasksViewMode
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.tasksCountsKey
import build.raft.app.data.tasksQueryLanes
import build.raft.app.data.tasksQueryScopeFilters
import build.raft.app.data.toTaskSummary
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.StringDesc
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.components.RaftSlotKey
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
 * Phone Tasks Board layout and per-column state (#proj-mobile:#680, #triage:#874):
 * - Columns are 232dp wide (matching Web's 232px column so phone width shows ~1.5 columns).
 * - Empty and collapsed columns wrap snugly at top inside a full-height drop-zone slot.
 * - Nothing frames a column: its cards and its empty box take the whole 232dp (raft-ui TaskBoardColumn).
 * - Populated expanded columns keep full-height bounded scroll inside the LazyRow.
 * - Loading columns show a subtle loading indicator instead of "No Todo tasks".
 * - Empty-state copy capitalizes status names ("No Todo tasks", "No Backlog tasks").
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class SharedTasksBoardLayoutUiTest {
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
    fun phoneBoardColumnsUse232dpWidthCompactEmptyCardAndCapitalizedCopy() = runRobolectricComposeUiTest {
        val queryState =
            boardQueryState(
                tasksByStatus = emptyMap(),
                countsByStatus = mapOf(TaskStatus.Backlog to 0, TaskStatus.Todo to 0),
                loadingStatuses = emptySet(),
            )
        setContent {
            Host {
                SharedTasksPanel(
                    state = TasksUiState(loadState = ScreenLoadState.Content(TasksContent(emptyMap(), emptyList()))),
                    onIntent = {},
                    initialPresentationOverride =
                        TasksPresentationState.Default.copy(
                            selectedMode = TasksViewMode.Board,
                            collapsedStatuses = setOf(TaskStatus.Backlog, TaskStatus.Done, TaskStatus.Closed),
                        ),
                    query = SharedTasksQueryBinding(queryState) {},
                )
            }
        }
        waitForIdle()

        // Collapsed Backlog column: 232dp wide and compact at top inside its full-height slot.
        val backlogSlot = onNodeWithTag(SharedTasksBoardTags.columnSlot(TaskStatus.Backlog)).getUnclippedBoundsInRoot()
        val backlogCard = onNodeWithTag(SharedTasksBoardTags.columnCard(TaskStatus.Backlog)).getUnclippedBoundsInRoot()
        val backlogWidth = backlogSlot.right - backlogSlot.left
        assertTrue(backlogWidth in 230.dp..234.dp, "expected 232dp board column width, saw $backlogWidth")
        val backlogSlotHeight = backlogSlot.bottom - backlogSlot.top
        val backlogCardHeight = backlogCard.bottom - backlogCard.top
        assertEquals(backlogSlot.top, backlogCard.top, "collapsed card stays top-aligned inside drop-zone slot")
        assertTrue(
            backlogCardHeight < backlogSlotHeight / 2f,
            "collapsed card ($backlogCardHeight) must stay compact vs full-height slot ($backlogSlotHeight)",
        )

        // Expanded empty Todo column: capitalized "No Todo tasks", compact card inside full-height slot.
        onNodeWithText("No Todo tasks").assertIsDisplayed()
        val todoSlot = onNodeWithTag(SharedTasksBoardTags.columnSlot(TaskStatus.Todo)).getUnclippedBoundsInRoot()
        val todoCard = onNodeWithTag(SharedTasksBoardTags.columnCard(TaskStatus.Todo)).getUnclippedBoundsInRoot()
        val todoWidth = todoSlot.right - todoSlot.left
        assertTrue(todoWidth in 230.dp..234.dp, "expected 232dp Todo column width, saw $todoWidth")
        val todoSlotHeight = todoSlot.bottom - todoSlot.top
        val todoCardHeight = todoCard.bottom - todoCard.top
        assertEquals(todoSlot.top, todoCard.top, "empty card stays top-aligned inside drop-zone slot")
        assertTrue(
            todoCardHeight < todoSlotHeight / 2f,
            "empty card ($todoCardHeight) must stay compact vs full-height slot ($todoSlotHeight)",
        )
        // The 32dp heading, 8dp, then the 64dp empty box.
        assertEquals(104f, todoCardHeight.value, 1f, "an empty column's height")
    }

    @Test
    fun loadingBoardColumnShowsSubtleLoadingInsteadOfEmptyCopy() = runRobolectricComposeUiTest {
        val queryState =
            boardQueryState(
                tasksByStatus = emptyMap(),
                countsByStatus = mapOf(TaskStatus.Todo to 1),
                loadingStatuses = setOf(TaskStatus.Todo),
            )
        setContent {
            Host {
                SharedTasksPanel(
                    state = TasksUiState(loadState = ScreenLoadState.Content(TasksContent(emptyMap(), emptyList()))),
                    onIntent = {},
                    initialPresentationOverride =
                        TasksPresentationState.Default.copy(
                            selectedMode = TasksViewMode.Board,
                            collapsedStatuses = setOf(TaskStatus.Backlog, TaskStatus.Done, TaskStatus.Closed),
                        ),
                    query = SharedTasksQueryBinding(queryState) {},
                )
            }
        }
        waitForIdle()

        onNodeWithTag(SharedTasksBoardTags.columnLoading(TaskStatus.Todo)).assertIsDisplayed()
        assertTrue(
            onAllNodes(hasText("No Todo tasks")).fetchSemanticsNodes().isEmpty(),
            "loading column must not flash 'No Todo tasks'",
        )
    }

    @Test
    fun populatedTodoColumnRendersTaskAndKeepsFullHeightScrollContainer() = runRobolectricComposeUiTest {
        val todoTask = boardTask(number = 42, title = "Fix board per-column fetch", status = "todo")
        val nextTask = boardTask(number = 43, title = "Next in the column", status = "todo")
        val queryState =
            boardQueryState(
                tasksByStatus = mapOf(TaskStatus.Todo to listOf(todoTask, nextTask)),
                countsByStatus = mapOf(TaskStatus.Todo to 2, TaskStatus.Done to 440),
                loadingStatuses = emptySet(),
            )
        setContent {
            Host {
                SharedTasksPanel(
                    state = TasksUiState(loadState = ScreenLoadState.Content(TasksContent(emptyMap(), listOf(todoTask, nextTask)))),
                    onIntent = {},
                    initialPresentationOverride =
                        TasksPresentationState.Default.copy(
                            selectedMode = TasksViewMode.Board,
                            collapsedStatuses = setOf(TaskStatus.Backlog, TaskStatus.Done, TaskStatus.Closed),
                        ),
                    query = SharedTasksQueryBinding(queryState) {},
                )
            }
        }
        waitForIdle()

        onNodeWithText("Fix board per-column fetch").assertIsDisplayed()
        assertTrue(onAllNodes(hasText("No Todo tasks")).fetchSemanticsNodes().isEmpty())

        val todoSlot = onNodeWithTag(SharedTasksBoardTags.columnSlot(TaskStatus.Todo)).getUnclippedBoundsInRoot()
        val todoCard = onNodeWithTag(SharedTasksBoardTags.columnCard(TaskStatus.Todo)).getUnclippedBoundsInRoot()
        val todoSlotHeight = todoSlot.bottom - todoSlot.top
        val todoCardHeight = todoCard.bottom - todoCard.top
        assertTrue(
            (todoSlotHeight - todoCardHeight).value in -2f..2f,
            "populated column card ($todoCardHeight) must match bounded slot height ($todoSlotHeight) for scrolling",
        )

        val cards = onAllNodes(SemanticsMatcher.expectValue(RaftSlotKey, "task-card"), useUnmergedTree = true)
        cards.assertCountEquals(2)
        val first = cards[0].getUnclippedBoundsInRoot()
        val second = cards[1].getUnclippedBoundsInRoot()
        assertEquals(232f, (first.right - first.left).value, 0.5f, "a card takes the column's whole width")
        assertEquals(todoSlot.left, first.left, "nothing insets the cards")
        assertEquals(8f, (second.top - first.bottom).value, 0.5f, "the gap between two cards")
    }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
        CompositionLocalProvider(
            LocalActivity provides RaftPageActivity(pager),
            LocalRaftSpinnerStillStep provides 0,
        ) {
            RaftDesignSystemTheme {
                Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) { content() }
            }
        }
    }
}

private fun boardTask(number: Int, title: String, status: String): TaskSummary =
    TaskWireDto(
        id = "board-task-$number",
        messageId = "msg-board-task-$number",
        channelId = "ch-mobile",
        channelName = "proj-mobile",
        channelType = "channel",
        taskNumber = number,
        title = title,
        status = status,
        createdByType = "user",
        createdById = "user-maya",
        createdByName = "Maya",
        createdAt = "2026-11-19T09:00:00Z",
        updatedAt = "2026-11-20T10:00:00Z",
        activityAt = "2026-11-20T10:00:00Z",
    ).toTaskSummary(diagnostics = {}) ?: error("fixture task #$number must map")

private fun boardQueryState(
    tasksByStatus: Map<TaskStatus, List<TaskSummary>>,
    countsByStatus: Map<TaskStatus, Int>,
    loadingStatuses: Set<TaskStatus>,
): TasksQueryState {
    val query = TasksPageQuery(scope = TasksPageScope.All, viewMode = TasksViewMode.Board)
    val doneSince = "2026-11-19T12:00:00Z"
    val lanes = tasksQueryLanes(query, doneSince = doneSince)
    val allTasks = tasksByStatus.values.flatten()
    val laneStates =
        lanes.associate { lane ->
            val status = lane.boardStatus ?: TaskStatus.Unknown
            val rows = tasksByStatus[status].orEmpty()
            val isLoading = status in loadingStatuses
            lane.key to
                TasksLaneState(
                    ids = rows.map { it.id.value },
                    keys = rows.associate { it.id.value to (it.activityAt ?: it.updatedAtLabel) },
                    loaded = !isLoading,
                    loading = isLoading,
                )
        }
    val counts = ServerTaskCounts(statuses = countsByStatus, relations = emptyMap())
    return TasksQueryState(
        query = query,
        started = true,
        viewerId = "user-viewer",
        doneSince = doneSince,
        lanes = lanes,
        laneStates = laneStates,
        tasks = allTasks.associateBy { it.id.value },
        counts = mapOf(tasksCountsKey(tasksQueryScopeFilters(doneSince)) to counts),
    )
}
