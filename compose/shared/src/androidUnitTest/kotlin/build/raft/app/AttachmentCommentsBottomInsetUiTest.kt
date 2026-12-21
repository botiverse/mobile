package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.AppLocale
import build.raft.app.data.ThreadAttachmentCommentDraft
import build.raft.app.data.ThreadAttachmentCommentsPage
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.shell.RaftHostWindowInsets
import build.raft.app.shell.raftBottomSafeAreaPadding
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadAttachmentCommentsDialogState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The attachment comments' box and drafts line stay above Android's navigation bar while the keyboard is closed. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h800dp-xxhdpi")
class AttachmentCommentsBottomInsetUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType
    private val windowIds = mutableListOf<String>()

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
        windowIds.forEach(RaftHostWindowInsets::remove)
    }

    // xxhdpi is 3px/dp: 144px is the 48dp 3-button bar, 72px the 24dp gesture bar.
    @Test
    fun commentBoxClearsThreeButtonNavigationBar() = assertCommentBoxClears(navBarPx = 144)

    @Test
    fun commentBoxClearsGestureNavigationBar() = assertCommentBoxClears(navBarPx = 72)

    @Test
    fun draftsLineSendButtonClearsThreeButtonNavigationBar() =
        runRobolectricComposeUiTest {
            show(navBarPx = 144) {
                RaftAttachmentCommentDraftStatusLine(
                    state =
                        RaftAttachmentCommentDraftsState().withLoadedDrafts(
                            listOf(
                                ThreadAttachmentCommentDraft(
                                    id = "d1",
                                    content = "tighten this cut",
                                    anchor = null,
                                    images = emptyList(),
                                    createdAt = "2026-12-19T10:00:00.000Z",
                                )
                            )
                        ),
                    onSend = {},
                    onRetryLoad = {},
                    bottomSafeArea = raftBottomSafeAreaPadding(),
                )
            }
            val sendBottom = onNodeWithText("Send").fetchSemanticsNode().boundsInRoot.bottom
            assertTrue(pageBottom() - sendBottom >= 144f, "Send ends at $sendBottom of ${pageBottom()}")
        }

    private fun assertCommentBoxClears(navBarPx: Int) =
        runRobolectricComposeUiTest {
            show(navBarPx) {
                RaftFilePreviewAttachmentCommentsPanel(
                    state =
                        ThreadAttachmentCommentsDialogState(
                            attachment = RaftThreadAttachmentItem(id = "att-1", name = "notes.md", mimeType = "text/markdown"),
                            status = "loaded",
                            page = ThreadAttachmentCommentsPage(comments = emptyList(), threadChannelId = "thread", viewer = null),
                        ),
                    onClose = {},
                    onDraftChange = {},
                    onRetry = {},
                    onSend = {},
                    onClearAnchor = {},
                )
            }
            val boxBottom =
                onNodeWithTag(AttachmentCommentComposerTestTag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.bottom
            assertTrue(pageBottom() - boxBottom >= navBarPx, "box ends at $boxBottom of ${pageBottom()}, bar is $navBarPx")
            // The panel grows by the bar, so the comments keep the height they have without one.
            val panelHeight = pageBottom() - onNodeWithTag(AboveTag).fetchSemanticsNode().boundsInRoot.bottom
            assertEquals(pageBottom() / 2 + navBarPx, panelHeight, absoluteTolerance = 2f)
        }

    private fun ComposeUiTest.pageBottom(): Float = onNodeWithTag(PageTag).fetchSemanticsNode().boundsInRoot.bottom

    private fun ComposeUiTest.show(navBarPx: Int, content: @Composable () -> Unit) {
        val windowId = "attachment-comments-inset-$navBarPx-${windowIds.size}"
        windowIds += windowId
        setContent {
            val pager =
                remember {
                    object : Pager() {}.apply {
                        pageData =
                            PageData(
                                JSONObject().apply {
                                    put("slockWindowId", windowId)
                                    put("navigationBarHeight", navBarPx.toString())
                                    put("safeAreaBottom", navBarPx.toString())
                                }
                            )
                    }
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                Column(Modifier.fillMaxSize().testTag(PageTag)) {
                    Spacer(Modifier.weight(1f).fillMaxWidth().testTag(AboveTag))
                    content()
                }
            }
        }
        waitForIdle()
    }

    private companion object {
        const val AboveTag = "attachment-comments-inset-above"
        const val PageTag = "attachment-comments-inset-page"
    }
}
