package build.raft.app

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextStyle
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RecordingRaftHaptics
import build.raft.app.thread.ThreadMessageActionSheet
import build.raft.app.thread.toThreadReplyMetadata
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
 * Robolectric Compose UI tests for share-out integration in [ThreadMessageActionSheet]:
 * - Channel / Lounge with `share_loop_v0` ON: Share appears after Forward, Copy link stays, and
 *   tapping Share dispatches without triggering Copy haptics.
 * - Direct Message with `share_loop_v0` ON (Kirby Decision 2): Share and Forward appear, Copy link
 *   is hidden.
 * - Flag OFF (`onShare = null`): Share does not appear and Copy link behaves as on main.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class ThreadShareOutSheetUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    private fun sampleMessage() =
        RaftThreadMessageItem(
            id = "m-share-1",
            authorId = "agent-1",
            authorName = "Kirby",
            seq = 1L,
            body = "Share this message cleanly.",
            timestampLabel = "2026-12-03T06:00:00Z",
        )

    private fun ComposeUiTest.rowNode(label: String) =
        onNode(hasClickAction() and hasText(label))

    private fun ComposeUiTest.advance(millis: Long) {
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeBy(millis)
        waitForIdle()
    }

    @Test
    fun channelAndLoungeSheetShowsShareAfterForwardWithCopyLinkAndNoCopyHaptics() =
        runRobolectricComposeUiTest {
            val haptics = RecordingRaftHaptics()
            var shared = 0
            mainClock.autoAdvance = false

            setContent {
                val message = sampleMessage()
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = false,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = false,
                    showReactionActions = true,
                    showCopyLinkAction = true,
                    showShareMessagesAction = true,
                    showCancelAction = false,
                    showDeleteAction = false,
                    showForwardAction = true,
                    onDismiss = {},
                    onCopyLink = {},
                    onReply = {},
                    onCopy = {},
                    onCopyCustomText = {},
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = {},
                    onShare = { shared += 1 },
                    haptics = haptics,
                )
            }
            advance(400)

            val forwardTop = rowNode("Forward").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            val shareTop = rowNode("Share").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            assertTrue(shareTop > forwardTop, "Share should appear below Forward")
            rowNode("Copy link").assertIsDisplayed()

            rowNode("Share").performClick()
            advance(120)
            assertEquals(1, shared)
            assertTrue(haptics.played.isEmpty(), "Share must not fire copy haptics, got ${haptics.played}")
        }

    @Test
    fun directMessageSheetHidesCopyLinkWhileKeepingShareAndForward() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false

            setContent {
                val message = sampleMessage()
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = false,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = false,
                    showReactionActions = true,
                    showCopyLinkAction = false,
                    showShareMessagesAction = true,
                    showCancelAction = false,
                    showDeleteAction = false,
                    showForwardAction = true,
                    onDismiss = {},
                    onCopyLink = {},
                    onReply = {},
                    onCopy = {},
                    onCopyCustomText = {},
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = {},
                    onShare = {},
                )
            }
            advance(400)

            rowNode("Forward").assertIsDisplayed()
            rowNode("Share").assertIsDisplayed()
            rowNode("Copy link").assertDoesNotExist()
        }

    @Test
    fun flagOffSheetLeavesMenuUnchangedWithoutShareRow() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false

            setContent {
                val message = sampleMessage()
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = false,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = false,
                    showReactionActions = true,
                    showCopyLinkAction = true,
                    showShareMessagesAction = true,
                    showCancelAction = false,
                    showDeleteAction = false,
                    showForwardAction = true,
                    onDismiss = {},
                    onCopyLink = {},
                    onReply = {},
                    onCopy = {},
                    onCopyCustomText = {},
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = {},
                    onShare = null,
                )
            }
            advance(400)

            rowNode("Forward").assertIsDisplayed()
            rowNode("Copy link").assertIsDisplayed()
            rowNode("Share").assertDoesNotExist()
        }
}
