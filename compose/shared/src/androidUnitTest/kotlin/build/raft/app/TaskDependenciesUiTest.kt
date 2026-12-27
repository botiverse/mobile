package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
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
import build.raft.app.data.ScreenError
import build.raft.app.data.TaskAfterNotice
import build.raft.app.data.TaskAfterNoticeActor
import build.raft.app.data.TaskAfterNoticeActorKind
import build.raft.app.data.TaskAfterNoticeEvent
import build.raft.app.data.TaskAfterRefusalCodes
import build.raft.app.data.TaskAfterUpdateResult
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.openTaskAfterNumbers
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toMessageMetadata
import build.raft.app.model.ChannelId
import build.raft.app.model.TaskAfterRef
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ADD_TASK_DEPENDENCY_MENU_ITEM_ID
import build.raft.app.thread.DELETE_TASK_MENU_ITEM_ID
import build.raft.app.thread.ThreadHeaderOverflowMenuLabels
import build.raft.app.thread.resolveLocalizedSystemNotice
import build.raft.app.thread.threadHeaderOverflowMenuItems
import build.raft.designsystem.text.RaftText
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
 * Compose UI tests for task dependencies (`#wg-mobile-sync:#615`, botiverse/slock `#19969`):
 * flag-off hiding, viewing "Starts after" / "Comes before", clicking chips, adding/removing a
 * dependency, refusal banner feedback, status menu holding In Progress, compact row badge, and
 * localized `task-after` conversation notices.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class TaskDependenciesUiTest {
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

    private val channelId = ChannelId("channel-eng")

    private val task64 =
        TaskSummary(
            id = TaskId("task-64"),
            title = "Write API docs",
            status = TaskStatus.Todo,
            taskNumber = 64,
            channelId = channelId,
            updatedAtLabel = "2026-12-24T18:00:00Z",
        )

    private val task65 =
        TaskSummary(
            id = TaskId("task-65"),
            title = "Phase 1: schema",
            status = TaskStatus.InProgress,
            taskNumber = 65,
            channelId = channelId,
            updatedAtLabel = "2026-12-24T18:00:00Z",
        )

    private val task66 =
        TaskSummary(
            id = TaskId("task-66"),
            title = "Phase 2: mobile UI",
            status = TaskStatus.Todo,
            taskNumber = 66,
            channelId = channelId,
            updatedAtLabel = "2026-12-24T18:00:00Z",
            after = listOf(TaskAfterRef(65, "Phase 1: schema", TaskStatus.InProgress)),
            before = listOf(TaskAfterRef(67, "Phase 3: rollout", TaskStatus.Todo)),
            beforeCount = 1,
            afterReported = true,
            beforeReported = true,
        )

    private val task67 =
        TaskSummary(
            id = TaskId("task-67"),
            title = "Phase 3: rollout",
            status = TaskStatus.Todo,
            taskNumber = 67,
            channelId = channelId,
            updatedAtLabel = "2026-12-24T18:00:00Z",
            after = listOf(TaskAfterRef(66, "Phase 2: mobile UI", TaskStatus.Todo)),
            afterReported = true,
        )

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme { content() }
        }
    }

    @Test
    fun flagOffHidesAddControlsWhileKeepingExistingDependenciesVisibleAndRemovable() =
        runRobolectricComposeUiTest {
            val flagEnabled = mutableStateOf(false)
            val removed = mutableListOf<Int>()
            val opened = mutableListOf<Int>()
            setContent {
                Host {
                    val scrollState = remember { TaskHeadScrollState() }
                    val enabled by flagEnabled
                    Column(Modifier.fillMaxSize()) {
                        TaskConversationHeadRoute(
                            task = task66,
                            state = TaskConversationHeaderState(ChannelId("conv-66")),
                            details = TaskConversationDetailsState(),
                            statusUpdating = false,
                            assigneeCandidates = emptyList(),
                            timeContext = null,
                            onUpdateStatus = {},
                            onAssign = {},
                            onOpenSource = null,
                            onOpenEarlierDiscussion = null,
                            scrollState = scrollState,
                            placement = TaskHeadPlacement.FirstRow,
                            boardTasks = listOf(task64, task65, task66, task67),
                            boardLoaded = true,
                            taskDependenciesWriteEnabled = enabled,
                            onUpdateAfter = { _, remove ->
                                removed += remove
                                TaskAfterUpdateResult.Saved(task66.copy(after = emptyList()))
                            },
                            onOpenDependencyTask = { target -> target.taskNumber?.let(opened::add) },
                        )
                    }
                }
            }
            waitForIdle()

            // Flag OFF: Starts after and Comes before show, chips open, × removes, but + Add is hidden.
            onNodeWithText("Starts after", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Comes before", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("${TaskAfterTags.ItemChip}-65").assertIsDisplayed()
            onNodeWithTag("${TaskAfterTags.ItemChip}-67").assertIsDisplayed()
            onNodeWithTag(TaskAfterTags.AddButton).assertDoesNotExist()

            // Tapping a dependency chip opens the live task; tapping × removes it.
            onNodeWithTag("${TaskAfterTags.ItemChip}-65").performClick()
            waitForIdle()
            assertEquals(listOf(65), opened)

            onNodeWithTag("${TaskAfterTags.RemoveButton}-65").performClick()
            waitForIdle()
            assertEquals(listOf(65), removed)

            // Toggle flag ON: + Add appears in the Starts after row.
            flagEnabled.value = true
            waitForIdle()
            onNodeWithTag(TaskAfterTags.AddButton).assertIsDisplayed()
        }

    @Test
    fun overflowMenuOmitsAddDependencyWhenFlagOffAndPlacesItBeforeDeleteWhenOn() {
        val labels =
            ThreadHeaderOverflowMenuLabels(
                searchLabel = "Search in Task",
                viewInChannelLabel = "View in channel",
                addTaskDependencyLabel = "Add dependency",
                deleteTaskLabel = "Delete task",
            )
        val offItems =
            threadHeaderOverflowMenuItems(
                labels = labels,
                hasSearch = true,
                hasViewInChannel = true,
                taskFollowLabels = true,
                hasAddTaskDependency = false,
                hasDeleteTask = true,
            )
        assertFalse(offItems.any { it.id == ADD_TASK_DEPENDENCY_MENU_ITEM_ID })
        assertTrue(offItems.any { it.id == DELETE_TASK_MENU_ITEM_ID })

        val onItems =
            threadHeaderOverflowMenuItems(
                labels = labels,
                hasSearch = true,
                hasViewInChannel = true,
                taskFollowLabels = true,
                hasAddTaskDependency = true,
                hasDeleteTask = true,
            )
        val addIndex = onItems.indexOfFirst { it.id == ADD_TASK_DEPENDENCY_MENU_ITEM_ID }
        val deleteIndex = onItems.indexOfFirst { it.id == DELETE_TASK_MENU_ITEM_ID }
        assertTrue(addIndex >= 0 && deleteIndex == addIndex + 1)
    }

    @Test
    fun addPickerAddsCandidateAndRefusalBannerDisplaysAndDismisses() =
        runRobolectricComposeUiTest {
            val added = mutableListOf<Int>()
            val traceId = "0123456789abcdef0123456789abcdef"
            var nextResult: TaskAfterUpdateResult =
                TaskAfterUpdateResult.Conflict(
                    error =
                        ScreenError(
                            code = "tasks_after_409",
                            retryable = false,
                            serverMessage = "#64 already starts after #66, so #66 can't start after #64.",
                            serverCode = TaskAfterRefusalCodes.CYCLE,
                            traceId = traceId,
                        )
                )
            setContent {
                Host {
                    val scrollState = remember { TaskHeadScrollState() }
                    Column(Modifier.fillMaxSize()) {
                        TaskConversationHeadRoute(
                            task = task66,
                            state = TaskConversationHeaderState(ChannelId("conv-66")),
                            details = TaskConversationDetailsState(),
                            statusUpdating = false,
                            assigneeCandidates = emptyList(),
                            timeContext = null,
                            onUpdateStatus = {},
                            onAssign = {},
                            onOpenSource = null,
                            onOpenEarlierDiscussion = null,
                            scrollState = scrollState,
                            placement = TaskHeadPlacement.Page,
                            boardTasks = listOf(task64, task65, task66, task67),
                            boardLoaded = true,
                            taskDependenciesWriteEnabled = true,
                            onUpdateAfter = { add, _ ->
                                added += add
                                nextResult
                            },
                        )
                        TaskConversationHeadRoute(
                            task = task66,
                            state = TaskConversationHeaderState(ChannelId("conv-66")),
                            details = TaskConversationDetailsState(),
                            statusUpdating = false,
                            assigneeCandidates = emptyList(),
                            timeContext = null,
                            onUpdateStatus = {},
                            onAssign = {},
                            onOpenSource = null,
                            onOpenEarlierDiscussion = null,
                            scrollState = scrollState,
                            placement = TaskHeadPlacement.FirstRow,
                            boardTasks = listOf(task64, task65, task66, task67),
                            boardLoaded = true,
                            taskDependenciesWriteEnabled = true,
                            onUpdateAfter = { add, _ ->
                                added += add
                                nextResult
                            },
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithTag(TaskAfterTags.AddButton).performClick()
            waitForIdle()

            // Only #64 is eligible (#65 already added, #66 is self, #67 starts after #66).
            onNodeWithText("#64 Write API docs").assertIsDisplayed().performClick()
            waitForIdle()

            assertEquals(listOf(64), added)
            onNodeWithTag(TaskAfterTags.ErrorBanner).assertIsDisplayed()
            onNodeWithText("Couldn't change what #66 starts after").assertIsDisplayed()
            onNodeWithText("#64 already starts after #66, so #66 can't start after #64.").assertIsDisplayed()

            onNodeWithTag(TaskAfterTags.ErrorDismiss).performClick()
            waitForIdle()
            onNodeWithTag(TaskAfterTags.ErrorBanner).assertDoesNotExist()
        }

    @Test
    fun statusMenuHoldsInProgressWhilePrerequisiteIsOpenAndUnlocksWhenDone() =
        runRobolectricComposeUiTest {
            val prereqStatus = mutableStateOf(TaskStatus.InProgress)
            val statusUpdates = mutableListOf<TaskStatus>()
            setContent {
                Host {
                    val live65 = task65.copy(status = prereqStatus.value)
                    val scrollState = remember { TaskHeadScrollState() }
                    Column(Modifier.fillMaxSize()) {
                        TaskConversationHeadRoute(
                            task = task66,
                            state = TaskConversationHeaderState(ChannelId("conv-66")),
                            details = TaskConversationDetailsState(),
                            statusUpdating = false,
                            assigneeCandidates = emptyList(),
                            timeContext = null,
                            onUpdateStatus = { statusUpdates += it },
                            onAssign = {},
                            onOpenSource = null,
                            onOpenEarlierDiscussion = null,
                            scrollState = scrollState,
                            placement = TaskHeadPlacement.FirstRow,
                            boardTasks = listOf(live65, task66),
                            boardLoaded = true,
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithTag(TaskHeadStatusTestTag, useUnmergedTree = true).performClick()
            waitForIdle()

            // In progress option is disabled with explanation hint on the merged menu item node.
            onNode(hasText("In progress")).assertIsDisplayed().assertIsNotEnabled()
            onNode(hasText("Starts after #65, not done yet")).assertIsDisplayed()
            onNode(hasText("In progress")).performClick()
            waitForIdle()
            assertTrue(statusUpdates.isEmpty())

            // When prerequisite completes live, In progress unlocks and dispatches.
            prereqStatus.value = TaskStatus.Done
            waitForIdle()
            onNode(hasText("In progress")).assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(listOf(TaskStatus.InProgress), statusUpdates)
        }

    @Test
    fun compactTaskRowsRenderSingleManyAndNoAfterBadge() =
        runRobolectricComposeUiTest {
            val single = task66
            val multi =
                task66.copy(
                    id = TaskId("task-70"),
                    taskNumber = 70,
                    title = "Multi-prereq task",
                    after =
                        listOf(
                            TaskAfterRef(64, "Write API docs", TaskStatus.Todo),
                            TaskAfterRef(65, "Phase 1: schema", TaskStatus.InProgress),
                        ),
                )
            val clear = task64
            val board = listOf(task64, task65, single, multi)
            setContent {
                Host {
                    Column(Modifier.fillMaxSize()) {
                        SharedTasksCompactRow(
                            task = single,
                            variant = SharedTasksCompactRowVariant.Page,
                            narrow = true,
                            firstInGroup = true,
                            lastInGroup = false,
                            onClick = {},
                            openAfterTaskNumbers = openTaskAfterNumbers(single, board),
                        )
                        SharedTasksCompactRow(
                            task = multi,
                            variant = SharedTasksCompactRowVariant.Page,
                            narrow = true,
                            firstInGroup = false,
                            lastInGroup = false,
                            onClick = {},
                            openAfterTaskNumbers = openTaskAfterNumbers(multi, board),
                        )
                        SharedTasksCompactRow(
                            task = clear,
                            variant = SharedTasksCompactRowVariant.Page,
                            narrow = true,
                            firstInGroup = false,
                            lastInGroup = true,
                            onClick = {},
                            openAfterTaskNumbers = openTaskAfterNumbers(clear, board),
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithText("After #65").assertIsDisplayed()
            onNodeWithText("After 2 tasks").assertIsDisplayed()
            onNodeWithText("Write API docs").assertIsDisplayed()
        }

    @Test
    fun localizedTaskAfterNoticeRendersConversationEvents() =
        runRobolectricComposeUiTest {
            val unblocked =
                TaskAfterNotice(
                    event = TaskAfterNoticeEvent.Unblocked,
                    taskNumber = 66L,
                    title = "Phase 2: mobile UI",
                    afterTaskNumber = 65L,
                    afterTitle = "Phase 1: schema",
                )
            val added =
                TaskAfterNotice(
                    event = TaskAfterNoticeEvent.Added,
                    taskNumber = 66L,
                    title = "Phase 2: mobile UI",
                    afterTaskNumber = 65L,
                    afterTitle = "Phase 1: schema",
                    actor = TaskAfterNoticeActor(TaskAfterNoticeActorKind.User, "11111111-2222-3333-4444-555555555555", "Cody"),
                )
            setContent {
                Host {
                    val line1 =
                        resolveLocalizedSystemNotice(
                            content = "fallback 1",
                            systemSubtype = null,
                            metadata = unblocked.toMessageMetadata(),
                        )?.text.orEmpty()
                    val line2 =
                        resolveLocalizedSystemNotice(
                            content = "fallback 2",
                            systemSubtype = null,
                            metadata = added.toMessageMetadata(),
                        )?.text.orEmpty()
                    Column {
                        RaftText(line1)
                        RaftText(line2)
                    }
                }
            }
            waitForIdle()

            onNodeWithText("\uD83D\uDD13 #65 \"Phase 1: schema\" is done, so #66 \"Phase 2: mobile UI\" can start.").assertIsDisplayed()
            onNodeWithText("Cody set #66 to start after #65 \"Phase 1: schema\".").assertIsDisplayed()
        }
}
