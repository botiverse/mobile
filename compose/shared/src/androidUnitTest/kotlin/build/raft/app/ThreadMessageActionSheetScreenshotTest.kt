package build.raft.app

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextStyle
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentContextViewMenuEntryState
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.RaftBundledFiles
import build.raft.app.resources.Res
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadReactionAtlasImage
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageActionSheet
import build.raft.app.thread.ThreadMessageSheetDetent
import build.raft.app.thread.ThreadMessageSheetMode
import build.raft.app.thread.toThreadReplyMetadata
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * The message long-press action sheet ([ThreadMessageActionSheet], web MessageActionSheet) at
 * each of its heights: the actions at the compact, expanded and full detents, Select text and
 * Add reaction; light, and compact in dark. A typical menu: the quick reactions, then reply,
 * the task, copy, quote, select text, forward, select messages, save, translate and view context.
 * Reports land in `build/reports/home-screenshots/`; verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ThreadMessageActionSheetScreenshotTest {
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

    @Test
    fun compactLight() = capture("thread.message-action-sheet.compact", RaftAppAppearance.Light, detent = ThreadMessageSheetDetent.Compact)

    @Test
    fun compactDark() = capture("thread.message-action-sheet.compact.dark", RaftAppAppearance.Dark, detent = ThreadMessageSheetDetent.Compact)

    @Test
    fun expandedLight() = capture("thread.message-action-sheet.expanded", RaftAppAppearance.Light, detent = ThreadMessageSheetDetent.Expanded)

    @Test
    fun fullLight() = capture("thread.message-action-sheet.full", RaftAppAppearance.Light, detent = ThreadMessageSheetDetent.Full)

    @Test
    fun selectTextLight() = capture("thread.message-action-sheet.select-text", RaftAppAppearance.Light, mode = ThreadMessageSheetMode.SelectText)

    @Test
    fun emojiPickerLight() = capture("thread.message-action-sheet.emoji-picker", RaftAppAppearance.Light, mode = ThreadMessageSheetMode.EmojiPicker)

    private fun capture(
        name: String,
        appearance: RaftAppAppearance,
        mode: ThreadMessageSheetMode = ThreadMessageSheetMode.Actions,
        detent: ThreadMessageSheetDetent = ThreadMessageSheetDetent.Compact,
    ) = RaftRobolectricScreenshot.capture(
        name,
        appearance,
        reportDir = "build/reports/home-screenshots",
        activities = activities,
        root = { dialogFittedToItsWindow() },
    ) {
        Page {
            val atlas =
                remember {
                    val bytes = runBlocking { Res.readBytes(RaftBundledFiles.reactionAtlasV1.path) }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap()
                }
            val message =
                remember {
                    RaftThreadMessageItem(
                        id = "m1",
                        authorId = "agent-1",
                        authorName = "Lagoon",
                        seq = 1L,
                        body = "The 1.34 build is up on TestFlight. Long-press a message to try the new action sheet.",
                        timestampLabel = "2026-12-02T06:00:00Z",
                    )
                }
            CompositionLocalProvider(LocalThreadReactionAtlasImage provides atlas) {
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = true,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = true,
                    createTaskFromMessage = true,
                    showReactionActions = true,
                    showCopyLinkAction = true,
                    showShareMessagesAction = true,
                    showCancelAction = false,
                    showDeleteAction = false,
                    showTranslateAction = true,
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
                    viewContextState = AgentContextViewMenuEntryState.ShowOpen,
                    initialMode = mode,
                    initialDetent = detent,
                )
            }
        }
    }

    @Composable
    private fun Page(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) { RaftDesignSystemTheme { content() } }
    }

    /** As [TaskCreateFromMessageDialogScreenshotTest]: the sheet's window, its content measured to the window. */
    private fun dialogFittedToItsWindow(): android.view.View? {
        val decor = ShadowDialog.getLatestDialog()?.window?.decorView ?: return null
        val content = findCompose(decor) ?: return decor
        val parent = content.parent as? android.view.View ?: return decor
        val exactly = android.view.View.MeasureSpec.EXACTLY
        content.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(parent.width, exactly),
            android.view.View.MeasureSpec.makeMeasureSpec(parent.height, exactly),
        )
        content.layout(0, 0, parent.width, parent.height)
        return decor
    }

    private fun findCompose(view: android.view.View): android.view.View? {
        if (view is androidx.compose.ui.platform.ViewRootForTest) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) findCompose(view.getChildAt(index))?.let { return it }
        }
        return null
    }
}
