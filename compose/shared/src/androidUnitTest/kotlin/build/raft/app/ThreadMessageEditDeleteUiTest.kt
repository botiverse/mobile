package build.raft.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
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
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.MessageDeleteResult
import build.raft.app.data.MessageEditResult
import build.raft.app.data.MessageEditSource
import build.raft.app.data.MessageEditSourceResult
import build.raft.app.data.MessageHideResult
import build.raft.app.data.MessageMutationRefusal
import build.raft.app.data.RaftMessageMutationApi
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.TaskDetailLoad
import build.raft.app.data.TaskSourceMessagePreview
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadMessageMutationHost
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadLocalMessageMutation
import build.raft.app.thread.ThreadMessageDeleteConfirmTag
import build.raft.app.thread.ThreadMessageDeleteDialog
import build.raft.app.thread.ThreadMessageDeleteScopeEveryoneTag
import build.raft.app.thread.ThreadMessageDeleteScopeMeTag
import build.raft.app.thread.ThreadMessageEditAccessory
import build.raft.app.thread.ThreadMessageEditCancelTag
import build.raft.app.thread.ThreadMessageEditComposerPort
import build.raft.app.thread.ThreadMessageEditConflictOverwriteTag
import build.raft.app.thread.ThreadMessageEditConflictViewTag
import build.raft.app.thread.ThreadMessageEditLoadingTag
import build.raft.app.thread.ThreadMessageEditedMarker
import build.raft.app.thread.ThreadMessageMutationHost
import build.raft.app.thread.ThreadMessageMutationToast
import build.raft.app.thread.ThreadMessageRetractedBody
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #proj-mobile:#523 (`message_edit_delete_v0`, design "编辑与删除消息" v18): the delete confirm,
 * the editing bar with the two-device conflict, and the "(edited)" marker, on Robolectric.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ThreadMessageEditDeleteUiTest {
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

    private val created = "2026-12-02T08:00:00.000Z"
    private val createdMillis = parseRaftTimestampEpochMillisOrNull(created)!!
    private val message =
        RaftThreadMessageItem(
            id = "m1",
            authorId = "u-me",
            authorName = "Ada",
            authorKind = "human",
            isOwn = true,
            timestampLabel = created,
            createdAtEpochMillis = createdMillis,
            body = "hello",
            // A list row: the server sends mutableUntil but no bodyRevision.
            mutableUntil = "2026-12-02T08:02:00.000Z",
        )

    private class FakeApi : RaftMessageMutationApi {
        val edits = ArrayDeque<MessageEditResult>()
        val editRevisions = mutableListOf<Long>()
        var deletes = 0
        var hides = 0

        /** When set, `GET .../edit` waits for it (the bar's loading state). */
        var sourceGate: CompletableDeferred<Unit>? = null

        override suspend fun editSource(serverId: ServerId, messageId: String): MessageEditSourceResult {
            sourceGate?.await()
            return MessageEditSourceResult.Ready(MessageEditSource("hello", 1L, "2026-12-02T08:02:00.000Z"))
        }

        override suspend fun edit(serverId: ServerId, messageId: String, content: String, expectedRevision: Long, requestId: String): MessageEditResult {
            editRevisions += expectedRevision
            return edits.removeFirst()
        }

        override suspend fun deleteForEveryone(serverId: ServerId, messageId: String): MessageDeleteResult {
            deletes++
            return MessageDeleteResult.Deleted("2026-12-02T08:01:00.000Z", "author")
        }

        override suspend fun hideForMe(serverId: ServerId, messageId: String): MessageHideResult {
            hides++
            return MessageHideResult.Done(messageId = messageId, channelId = "c1", hiddenForMe = false)
        }
    }

    private class Composer : ThreadMessageEditComposerPort {
        var text = "draft"

        override fun currentText() = text

        override fun replaceText(text: String, focus: Boolean) {
            this.text = text
        }
    }

    private fun host(
        api: FakeApi,
        composer: Composer,
        applied: MutableList<ThreadLocalMessageMutation>,
        toasts: MutableList<ThreadMessageMutationToast>,
        nowMillis: Long = createdMillis + 1_000,
    ) =
        ThreadMessageMutationHost(
            serverId = "s1",
            api = api,
            composer = composer,
            applyLocal = { applied += it },
            toast = { toasts += it },
            scope = CoroutineScope(Dispatchers.Unconfined),
            nowMillis = { nowMillis },
        )

    @Test
    fun deleteConfirmShowsTwoOptionsSwitchesCopyAndWaitsForUndoBeforeSending() = runRobolectricComposeUiTest {
        val api = FakeApi()
        val applied = mutableListOf<ThreadLocalMessageMutation>()
        val toasts = mutableListOf<ThreadMessageMutationToast>()
        val mutationHost = host(api, Composer(), applied, toasts)
        mutationHost.requestDelete(message, canPost = true)
        setContent { Host { ThreadMessageDeleteDialog(mutationHost) } }
        onNodeWithText("Delete this message?").assertIsDisplayed()
        onNodeWithTag(ThreadMessageDeleteScopeEveryoneTag).assertIsDisplayed()
        onNodeWithTag(ThreadMessageDeleteScopeMeTag).assertIsDisplayed()
        onNodeWithText("Ada deleted a message", substring = true).assertIsDisplayed()

        // Selecting Delete for me switches the consequence copy.
        onNodeWithTag(ThreadMessageDeleteScopeMeTag).performClick()
        waitForIdle()
        onNodeWithText("removed only on your side", substring = true).assertIsDisplayed()

        // Confirm closes dialog and enters the 5s Undo window without calling the API yet.
        onNodeWithTag(ThreadMessageDeleteConfirmTag).performClick()
        waitForIdle()
        assertNull(mutationHost.deleteRequest.value)
        assertEquals(0, api.hides)
        assertEquals(0, api.deletes)
        assertTrue("m1" in mutationHost.pendingLocalDeletes.value.hiddenForMe)

        // Tapping Undo cancels before any network call.
        val undoToast = toasts.filterIsInstance<ThreadMessageMutationToast.DeleteUndo>().single()
        undoToast.onUndo()
        assertTrue(mutationHost.pendingLocalDeletes.value.isEmpty)
        assertEquals(0, api.hides)

        // Confirm again and flush (simulating background / leaving screen) -> sends PUT .../hidden.
        mutationHost.requestDelete(message, canPost = true)
        mutationHost.selectDeleteChoice(build.raft.app.thread.ThreadMessageDeleteChoice.ForMe)
        mutationHost.confirmDelete()
        mutationHost.flushAllPendingDeletes()
        assertEquals(1, api.hides)
        assertEquals(listOf<ThreadLocalMessageMutation>(ThreadLocalMessageMutation.Hidden("m1", keepPlaceholder = false)), applied)
    }

    @Test
    fun deleteDialogWindowExpiryDisablesForEveryoneAndSwitchesToForMe() = runRobolectricComposeUiTest {
        val api = FakeApi()
        val mutationHost = host(api, Composer(), mutableListOf(), mutableListOf())
        mutationHost.requestDelete(message, canPost = true)
        setContent { Host { ThreadMessageDeleteDialog(mutationHost) } }
        onNodeWithTag(ThreadMessageDeleteScopeEveryoneTag).assertIsDisplayed()

        mutationHost.onDeleteWindowClosed("m1")
        waitForIdle()
        onNodeWithText("Past 2 minutes").assertIsDisplayed()
        onNodeWithText("removed only on your side", substring = true).assertIsDisplayed()

        onNodeWithTag(ThreadMessageDeleteConfirmTag).performClick()
        waitForIdle()
        mutationHost.flushAllPendingDeletes()
        assertEquals(0, api.deletes)
        assertEquals(1, api.hides)
    }

    @Test
    fun othersMessageShowsSingleOptionDeleteForMeOnlyDialogWithoutRadios() = runRobolectricComposeUiTest {
        val api = FakeApi()
        val mutationHost = host(api, Composer(), mutableListOf(), mutableListOf())
        val otherMessage = message.copy(id = "m-other", authorId = "u-other", authorName = "Bob", isOwn = false)
        mutationHost.requestDelete(otherMessage, canPost = true)
        setContent { Host { ThreadMessageDeleteDialog(mutationHost) } }
        onNodeWithText("Delete this message for you only?").assertIsDisplayed()
        onNodeWithText("Others still see it, and agents aren’t affected.").assertIsDisplayed()
        onNodeWithTag(ThreadMessageDeleteScopeEveryoneTag).assertDoesNotExist()
        onNodeWithTag(ThreadMessageDeleteScopeMeTag).assertDoesNotExist()
    }

    @Test
    fun hiddenForMePlaceholderShowsLocalizedCopyWithNoUndoButton() = runRobolectricComposeUiTest {
        setContent {
            Host {
                ThreadMessageRetractedBody(
                    textStyle = RaftTheme.typography.body,
                    hiddenForMe = true,
                )
            }
        }
        onNodeWithText("You deleted this message (only for you)").assertIsDisplayed()
        onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test
    fun activityRowWithLatestHiddenForMeShowsPlaceholderAndHidesSender() = runRobolectricComposeUiTest {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val row =
            InboxItem(
                key = "channel:c1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("c1"),
                channelName = "general",
                unreadCount = 0,
                lastMessageSenderName = "Ada",
                lastMessageSenderKind = MemberKind.Human,
                lastMessagePreview = "",
                latestHiddenForMe = true,
                lastMessageAt = "2026-12-02T08:05:00Z",
            )
        val context = ActivityConversationListContext(channelSymbolsByChannelId = mapOf("c1" to "#"))
        setContent {
            RaftTheme(appearance = RaftAppearance.Light, scale = RaftScale.Compact, pointerInput = RaftPointerInput.Touch) {
                ActivityConversationListRow(
                    item = row,
                    model = row.activityConversationRowModel(context, InboxFilter.All),
                    divider = false,
                    selected = false,
                    timeContext = null,
                    agentStatusResolver = EmptyRaftAgentStatusResolver,
                    canMarkDone = false,
                    openGestureKey = row.key,
                    captureMenuAnchor = false,
                    onOpen = {},
                    onOpenMenu = {},
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        waitForIdle()
        onNodeWithText("You deleted this message (only for you)", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Ada:", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun taskHeadSourceHiddenForMeShowsMutedPlaceholderAndStaysClickable() = runRobolectricComposeUiTest {
        var openedSource = 0
        val task =
            TaskSummary(
                id = TaskId("task-1"),
                title = "Check hidden source",
                status = TaskStatus.InProgress,
                taskNumber = 1,
                messageId = MessageId("task-1"),
                channelId = ChannelId("c1"),
                channelName = "general",
                channelType = "channel",
                updatedAtLabel = "2026-12-02T08:05:00Z",
                createdAt = "2026-12-02T08:00:00Z",
                sourceMessageId = MessageId("src-1"),
                sourceMessageReported = true,
                sourceRecorded = true,
            )
        val details =
            TaskConversationDetailsState(
                taskId = task.id,
                sourceMessageId = MessageId("src-1"),
                source =
                    TaskDetailLoad.Loaded(
                        TaskSourceMessagePreview(
                            messageId = MessageId("src-1"),
                            author = null,
                            firstLine = "",
                            createdAt = null,
                            hiddenForMe = true,
                        )
                    ),
            )
        setContent {
            Host {
                val scrollState = remember { TaskHeadScrollState() }
                TaskConversationHeadRoute(
                    task = task,
                    state = TaskConversationHeaderState(ChannelId("conv-1")),
                    details = details,
                    statusUpdating = false,
                    assigneeCandidates = emptyList(),
                    timeContext = null,
                    onUpdateStatus = {},
                    onAssign = {},
                    onOpenSource = { openedSource++ },
                    onOpenEarlierDiscussion = {},
                    scrollState = scrollState,
                    placement = TaskHeadPlacement.FirstRow,
                )
            }
        }
        waitForIdle()
        onNodeWithText("You deleted this message (only for you)", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(TaskHeadSourceFaceTestTag, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("You deleted this message (only for you)", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(1, openedSource)
    }

    @Test
    fun editingBarShowsTheConflictAndOverwritesOverTheCurrentVersion() = runRobolectricComposeUiTest {
        val api = FakeApi()
        val composer = Composer()
        val mutationHost = host(api, composer, mutableListOf(), mutableListOf())
        mutationHost.startEdit(message)
        assertEquals("hello", composer.text)
        api.edits += MessageEditResult.Refused(MessageMutationRefusal.RevisionConflict(2L, "theirs"))
        mutationHost.submitEdit("mine")
        setContent { Host { ThreadMessageEditAccessory(mutationHost) } }
        onNodeWithText("Editing").assertIsDisplayed()
        onNodeWithTag(ThreadMessageEditConflictViewTag).assertIsDisplayed()
        api.edits += MessageEditResult.Saved(3L, "t3")
        composer.text = "mine"
        onNodeWithTag(ThreadMessageEditConflictOverwriteTag).performClick()
        waitForIdle()
        assertEquals(listOf(1L, 2L), api.editRevisions)
        assertNull(mutationHost.editSession.value)
        assertEquals("draft", composer.text)
    }

    @Test
    fun cancelWhileTheVersionLoadsGivesTheDraftBack() = runRobolectricComposeUiTest {
        val composer = Composer()
        val api = FakeApi().apply { sourceGate = CompletableDeferred() }
        val mutationHost = host(api, composer, mutableListOf(), mutableListOf())
        mutationHost.startEdit(message)
        setContent { Host { ThreadMessageEditAccessory(mutationHost) } }
        onNodeWithTag(ThreadMessageEditLoadingTag).assertIsDisplayed()
        assertEquals("draft", composer.text)
        onNodeWithTag(ThreadMessageEditCancelTag).performClick()
        api.sourceGate?.complete(Unit)
        waitForIdle()
        assertNull(mutationHost.editSession.value)
        assertEquals("draft", composer.text)
    }

    @Test
    fun editedMarkerShowsOnlyWithAHost() = runRobolectricComposeUiTest {
        val mutationHost = host(FakeApi(), Composer(), mutableListOf(), mutableListOf())
        val edited = message.copy(editedAt = "2026-12-02T08:00:30.000Z")
        setContent {
            Host {
                CompositionLocalProvider(LocalThreadMessageMutationHost provides mutationHost) {
                    ThreadMessageEditedMarker(edited, RaftTheme.typography.footnote)
                }
            }
        }
        onNodeWithText("(edited)").assertIsDisplayed()
    }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftTheme(appearance = RaftAppearance.Light) {
                RaftDesignSystemTheme { content() }
            }
        }
    }
}
