package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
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
import build.raft.app.data.TaskAmendResult
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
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

/**
 * The compact task head (web slock #15639), as the conversation page composes it (its first row,
 * for a reader who may edit the task): one pencil beside the title opens the title and the
 * description together (artin 2026-12-11), with no Add a description of its own. There is no Created at row: Created by carries when the
 * task was created for screen readers (and as its tooltip under a pointer).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class TaskHeadCompactUiTest {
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

    private val artin = MemberProfile(id = MemberId("user-artin"), displayName = "artin", handle = "artin", kind = MemberKind.Human)

    private val task =
        TaskSummary(
            id = TaskId("task-41"),
            title = "Compact task head",
            status = TaskStatus.InProgress,
            taskNumber = 41,
            channelId = ChannelId("channel-apps"),
            channelName = "proj-apps",
            creator = artin,
            updatedAtLabel = "2026-11-08T10:30:00.000Z",
            createdAt = "2026-11-08T10:30:00.000Z",
            revision = 3L,
        )

    @Test
    fun onePencilBesideTheTitleOpensTheTitleAndTheDescriptionTogether() =
        runRobolectricComposeUiTest {
            val scrollState = TaskHeadScrollState()
            setContent { Host { Head(task, scrollState) } }

            val title = onNodeWithText("Compact task head").getBoundsInRoot()
            val pencil = onNodeWithTag(TaskHeadEditTestTag, useUnmergedTree = true).getBoundsInRoot()
            // An icon button named for screen readers, on the title's line after it.
            onNodeWithContentDescription("Edit title and description").assertExists()
            assertTrue(pencil.left >= title.right, "the pencil is not after the title: title=$title pencil=$pencil")
            // No Add a description of any kind beside it, nor a row of its own.
            onNodeWithContentDescription("Add a description").assertDoesNotExist()
            onNodeWithText("Add a description").assertDoesNotExist()

            onNodeWithTag(TaskHeadEditTestTag, useUnmergedTree = true).performClick()
            waitForIdle()

            assertTrue(scrollState.edit.isOpen)
            val titleInput = onNodeWithTag(TaskHeadTitleInputTestTag, useUnmergedTree = true).getBoundsInRoot()
            val descriptionInput = onNodeWithTag(TaskHeadDescriptionInputTestTag, useUnmergedTree = true).getBoundsInRoot()
            assertTrue(descriptionInput.top >= titleInput.bottom, "the description's field is not under the title's")
            // No description yet: its field shows the placeholder.
            onNodeWithText("Add a description…", useUnmergedTree = true).assertExists()
            // While it is open, the pencil is gone.
            onNodeWithTag(TaskHeadEditTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun noPencilBeforeTheDescriptionIsLoaded() =
        runRobolectricComposeUiTest {
            setContent { Host { Head(task.copy(descriptionLoaded = false), remember { TaskHeadScrollState() }) } }
            onNodeWithTag(TaskHeadEditTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun createdByCarriesWhenTheTaskWasCreatedAndThereIsNoCreatedAtRow() =
        runRobolectricComposeUiTest {
            setContent { Host { Head(task, remember { TaskHeadScrollState() }) } }

            onNodeWithText("Created at").assertDoesNotExist()
            // Read after the creator's name, on the node a screen reader stops at.
            onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Created at Nov 8, 2026, 10:30"))
                .assert(hasText("artin"))
            // Web TaskProperties: Created by stays plain text with no avatar face.
            onNodeWithTag(TaskHeadCreatorFaceTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun statusAndAssigneeSitOnOneRowWithAvatarYouAndSourceNotRecorded() =
        runRobolectricComposeUiTest {
            var openedProfile: TaskHeadPerson? = null
            val assignedTask = task.copy(assignee = artin, sourceRecorded = false, sourceMessageId = null)
            setContent {
                Host {
                    Head(
                        task = assignedTask,
                        scrollState = remember { TaskHeadScrollState() },
                        viewerUserId = "user-artin",
                        onOpenAssigneeProfile = { openedProfile = it },
                    )
                }
            }

            val statusBounds = onNodeWithTag(TaskHeadStatusTestTag, useUnmergedTree = true).getBoundsInRoot()
            val assigneeBounds = onNodeWithTag(TaskHeadAssigneeTestTag, useUnmergedTree = true).getBoundsInRoot()
            assertTrue(
                kotlin.math.abs(statusBounds.top.value - assigneeBounds.top.value) < 12f,
                "Status and Assignee should sit on one row on a 360dp phone: status=$statusBounds assignee=$assigneeBounds",
            )
            assertTrue(
                assigneeBounds.left >= statusBounds.right,
                "Assignee should follow Status on the same row: status=$statusBounds assignee=$assigneeBounds",
            )
            onNodeWithText("You").assertExists()
            onNodeWithContentDescription("Open artin's profile").assertExists()
            onNodeWithText("Source").assertExists()
            onNodeWithText("Not recorded").assertExists()
            onNodeWithTag(TaskHeadAssigneeAvatarTestTag, useUnmergedTree = true).assertExists().performClick()
            waitForIdle()
            assertEquals(TaskHeadPerson(MemberKind.Human, "user-artin"), openedProfile)
        }

    @Test
    fun pullDownShowsBackToTopButtonOnTitleRowAndKeepsCardNonClickable() =
        runRobolectricComposeUiTest {
            val scrollState = TaskHeadScrollState().apply {
                updateHeadInView(false)
                toggleFloat()
            }
            var backToTopCalls = 0
            var openedProfile: TaskHeadPerson? = null
            val assignedTask = task.copy(assignee = artin)
            setContent {
                Host {
                    CompositionLocalProvider(
                        LocalTaskHeadPullDownBackToTop provides { backToTopCalls += 1 },
                    ) {
                        Head(
                            task = assignedTask,
                            scrollState = scrollState,
                            placement = TaskHeadPlacement.PullDown,
                            viewerUserId = "user-artin",
                            onOpenAssigneeProfile = { openedProfile = it },
                        )
                    }
                }
            }
            waitForIdle()

            // Button sits at far right of the title row with accessible name "Back to the top".
            val titleBounds = onNodeWithText("Compact task head").getBoundsInRoot()
            val buttonNode = onNodeWithTag(TaskHeadPullDownBackToTopTestTag, useUnmergedTree = true)
            buttonNode.assertExists()
            val buttonAction = onNodeWithContentDescription("Back to the top", useUnmergedTree = true)
            buttonAction.assertExists()
            val buttonBounds = buttonNode.getBoundsInRoot()
            assertTrue(
                buttonBounds.left >= titleBounds.right,
                "Back to top button should sit at the far right of the title row: title=$titleBounds button=$buttonBounds",
            )
            // No edit buttons appear in the pull-down placement.
            onNodeWithTag(TaskHeadEditTestTag, useUnmergedTree = true).assertDoesNotExist()

            // Task head body is NOT whole-card clickable; tapping the title does not dismiss or scroll.
            onNodeWithText("Compact task head").performClick()
            waitForIdle()
            assertTrue(scrollState.floatOpen)
            assertEquals(0, backToTopCalls)

            // Interactive controls inside the head keep working.
            onNodeWithTag(TaskHeadAssigneeAvatarTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(TaskHeadPerson(MemberKind.Human, "user-artin"), openedProfile)
            assertTrue(scrollState.floatOpen)

            // Tapping the chevrons-up button closes the pull-down and triggers back-to-top once.
            buttonAction.performClick()
            waitForIdle()
            assertFalse(scrollState.floatOpen)
            assertEquals(1, backToTopCalls)
        }

    @Test
    fun firstRowAndPendingPullDownDoNotShowBackToTopButton() =
        runRobolectricComposeUiTest {
            val firstRowScrollState = TaskHeadScrollState()
            setContent {
                Host {
                    CompositionLocalProvider(
                        LocalTaskHeadPullDownBackToTop provides { error("must not run in FirstRow") },
                    ) {
                        Head(
                            task = task,
                            scrollState = firstRowScrollState,
                            placement = TaskHeadPlacement.FirstRow,
                            onBackToTop = { error("must not run in FirstRow") },
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithTag(TaskHeadPullDownBackToTopTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Back to the top").assertDoesNotExist()
        }

    @Test
    fun pullDownWithoutBackToTopHandlerDoesNotShowBackToTopButton() =
        runRobolectricComposeUiTest {
            val pendingScrollState = TaskHeadScrollState().apply {
                updateHeadInView(false)
                toggleFloat()
            }
            setContent {
                Host {
                    Head(
                        task = task,
                        scrollState = pendingScrollState,
                        placement = TaskHeadPlacement.PullDown,
                    )
                }
            }
            waitForIdle()
            onNodeWithText("Compact task head").assertExists()
            onNodeWithTag(TaskHeadPullDownBackToTopTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Back to the top").assertDoesNotExist()
        }

    @Test
    fun wideTouchTaskBarTitleStacksRefAboveTaskLabel() =
        runRobolectricComposeUiTest {
            setContent {
                Host {
                    RaftTheme(scale = RaftScale.Wide, pointerInput = RaftPointerInput.Touch) {
                        TaskConversationBarTitle(
                            chrome =
                                TaskConversationHeaderChrome(
                                    ref = "#design:#212",
                                    taskNumber = 212,
                                    status = TaskStatus.InProgress,
                                    assigneeName = "Cindy",
                                    assigneeKind = MemberKind.Agent,
                                    summarized = false,
                                    followed = true,
                                    onToggleHeadFloat = {},
                                    onViewInChannel = {},
                                    onToggleFollow = {},
                                ),
                        )
                    }
                }
            }
            waitForIdle()
            val refBounds = onNodeWithText(":#212").getBoundsInRoot()
            val labelBounds = onNodeWithText("Task #212").getBoundsInRoot()
            assertTrue(
                refBounds.top < labelBounds.top,
                "wide touch task header stacks #design:#212 above Task #212 (ref=$refBounds, label=$labelBounds)",
            )
        }

    @Test
    fun wideFinePointerTaskBarTitleKeepsLabelAndRefInline() =
        runRobolectricComposeUiTest {
            setContent {
                Host {
                    RaftTheme(scale = RaftScale.Wide, pointerInput = RaftPointerInput.Fine) {
                        TaskConversationBarTitle(
                            chrome =
                                TaskConversationHeaderChrome(
                                    ref = "#design:#212",
                                    taskNumber = 212,
                                    status = TaskStatus.InProgress,
                                    assigneeName = "Cindy",
                                    assigneeKind = MemberKind.Agent,
                                    summarized = false,
                                    followed = true,
                                    onToggleHeadFloat = {},
                                    onViewInChannel = {},
                                    onToggleFollow = {},
                                ),
                        )
                    }
                }
            }
            waitForIdle()
            val labelBounds = onNodeWithText("Task #212").getBoundsInRoot()
            val refBounds = onNodeWithText(":#212").getBoundsInRoot()
            assertTrue(
                labelBounds.right <= refBounds.left,
                "wide fine-pointer task header places Task #212 inline before #design:#212 (label=$labelBounds, ref=$refBounds)",
            )
        }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) { RaftDesignSystemTheme { content() } }
    }

    /** The head as the conversation page draws it, with the title and description editable. */
    @Composable
    private fun Head(
        task: TaskSummary,
        scrollState: TaskHeadScrollState,
        placement: TaskHeadPlacement = TaskHeadPlacement.FirstRow,
        viewerUserId: String? = null,
        onOpenAssigneeProfile: ((TaskHeadPerson) -> Unit)? = null,
        onBackToTop: (() -> Unit)? = null,
    ) {
        Box(Modifier.fillMaxSize()) {
            TaskConversationHeadRoute(
                task = task,
                state = TaskConversationHeaderState(ChannelId("conv-41")),
                details = TaskConversationDetailsState(),
                statusUpdating = false,
                assigneeCandidates = listOf(artin),
                timeContext = null,
                onUpdateStatus = {},
                onAssign = {},
                onOpenSource = {},
                onOpenEarlierDiscussion = {},
                onOpenCreator = {},
                scrollState = scrollState,
                placement = placement,
                onAmend = { _, _ -> TaskAmendResult.Stale(currentRevision = null) },
                viewerUserId = viewerUserId,
                onOpenAssigneeProfile = onOpenAssigneeProfile,
                onBackToTop = onBackToTop,
            )
        }
    }
}
