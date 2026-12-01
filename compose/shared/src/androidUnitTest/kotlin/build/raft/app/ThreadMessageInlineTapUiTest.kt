package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadReactionItem
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.ThreadMessageTranslationIndicatorAction
import build.raft.app.thread.ThreadMessageTranslationIndicatorUi
import build.raft.app.thread.ThreadMessageTranslationUi
import build.raft.app.thread.raftMessageBodyTextStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #proj-mobile #498 (Artea, Android 1.32): the first tap on a message's small "Show translation"
 * link opened the message's reply thread instead of translating it. The finger landed a few dp
 * under the 16dp link, on the row, whose tap opens the thread. The rule
 * (ThreadMessageInlineControls): a tap on, or just beside, a control inside a message row is that
 * control's and never opens the thread; the row's tap still opens it everywhere else.
 *
 * Each inline control type: its tap runs its own action and the row's open-thread callback is not
 * called. mdpi: a px is a dp. See AGENTS.md "Compose UI tests".
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h800dp-mdpi")
class ThreadMessageInlineTapUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class Calls {
        val openedThreads = mutableListOf<String>()
        val translationToggles = mutableListOf<Unit>()
        val translationRetries = mutableListOf<Unit>()
        val taskMenus = mutableListOf<Unit>()
        val reactions = mutableListOf<String>()
        val attachments = mutableListOf<String>()
        val urls = mutableListOf<String>()
        val saves = mutableListOf<Unit>()
    }

    /**
     * [platformTouchTargets] false turns off Compose's own 48dp touch-target expansion around small
     * pointer-input nodes. In this harness it routes a near miss to the link by itself, but on
     * Artea's device the same kind of tap reached the row (the recording): it is per axis (a link at
     * least 48dp wide gets none sideways) and yields to any direct hit nearby. The near-miss cases
     * run without it so they test the row's own rule.
     */
    private fun ComposeUiTest.showRow(
        message: RaftThreadMessageItem,
        translation: ThreadMessageTranslationUi? = null,
        platformTouchTargets: Boolean = true,
    ): Calls {
        // Compose string resources read the app context through the shared SQLDelight holder.
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val calls = Calls()
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            val platform = LocalViewConfiguration.current
            val viewConfiguration =
                remember(platform, platformTouchTargets) {
                    if (platformTouchTargets) {
                        platform
                    } else {
                        object : ViewConfiguration by platform {
                            override val minimumTouchTargetSize: DpSize = DpSize.Zero
                        }
                    }
                }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalViewConfiguration provides viewConfiguration,
            ) {
                RaftDesignSystemTheme {
                    Column(Modifier.width(390.dp)) {
                        ThreadMessageCard(
                            message = message,
                            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                            timestampLabel = "8:01 AM",
                            showReactionAddAction = false,
                            onShowActions = {},
                            onOpenMember = {},
                            onOpenThread = { calls.openedThreads += it },
                            onOpenTask = {},
                            onOpenTaskStatusMenu = { calls.taskMenus += Unit },
                            onToggleReaction = { calls.reactions += it },
                            onToggleSave = { calls.saves += Unit },
                            onOpenAttachment = { calls.attachments += it },
                            onOpenMarkdownTag = { _, _ -> },
                            onOpenMarkdownUrl = { calls.urls += it },
                            translation = translation,
                            onToggleTranslationOriginal = { calls.translationToggles += Unit },
                            onRetryTranslation = { calls.translationRetries += Unit },
                        )
                    }
                }
            }
        }
        waitForIdle()
        return calls
    }

    private fun ComposeUiTest.boundsOf(text: String, substring: Boolean = false): Rect =
        onNodeWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** A finger tap at [point] (root px = dp), wherever it lands. */
    private fun ComposeUiTest.tapAt(point: Offset) {
        onRoot().performTouchInput { click(point) }
        waitForIdle()
    }

    private fun ComposeUiTest.tap(node: SemanticsNodeInteraction) {
        node.performTouchInput { click(center) }
        waitForIdle()
    }

    @Test
    fun tapOnTheShowTranslationLinkTranslatesAndDoesNotOpenTheThread() =
        runRobolectricComposeUiTest {
            val calls = showRow(message(), translation = showTranslation())
            tap(onNodeWithText("Show translation", useUnmergedTree = true))
            assertEquals(1, calls.translationToggles.size, "the link toggles the translation")
            assertEquals(emptyList(), calls.openedThreads, "the row's open-thread must not run")
        }

    @Test
    fun aFingerJustUnderTheShowTranslationLinkTranslatesInsteadOfOpeningTheThread() =
        runRobolectricComposeUiTest {
            // Artea's recording: the finger came down ~2dp under the link and ~3dp before its first
            // character (between the translate icon and the words), outside the link's 16dp box.
            // (Here the link ends the row, whose bottom inset is 4dp: 3dp under it is still the row.)
            val calls = showRow(message(), translation = showTranslation(), platformTouchTargets = false)
            val link = boundsOf("Show translation")
            tapAt(Offset(link.left - 3f, link.bottom + 3f))
            assertEquals(emptyList(), calls.openedThreads, "a near miss on the link must not open the thread")
            assertEquals(1, calls.translationToggles.size, "the near miss is the link's tap")
        }

    @Test
    fun aNearMissThatComposeAlsoGivesTheLinkTranslatesOnce() =
        runRobolectricComposeUiTest {
            // With Compose's own touch-target expansion on, the link may take the near miss itself:
            // the row must not run the action a second time.
            val calls = showRow(message(), translation = showTranslation())
            val link = boundsOf("Show translation")
            tapAt(Offset(link.left - 3f, link.bottom + 5f))
            assertEquals(1, calls.translationToggles.size)
            assertEquals(emptyList(), calls.openedThreads)
        }

    @Test
    fun tapOnTheTranslateIconRunsTheLinkAction() =
        runRobolectricComposeUiTest {
            val calls = showRow(message(), translation = showTranslation(), platformTouchTargets = false)
            val link = boundsOf("Show translation")
            // The 12dp icon sits 6dp before the words.
            tapAt(Offset(link.left - 12f, link.center.y))
            assertEquals(1, calls.translationToggles.size)
            assertEquals(emptyList(), calls.openedThreads)
        }

    @Test
    fun retryOnAFailedTranslationRetriesAndDoesNotOpenTheThread() =
        runRobolectricComposeUiTest {
            val failed =
                ThreadMessageTranslationUi(
                    messageId = MessageId,
                    indicator =
                        ThreadMessageTranslationIndicatorUi(
                            actionLabel = "Retry",
                            message = "Translation unavailable",
                            failed = true,
                            action = ThreadMessageTranslationIndicatorAction.Retry,
                        ),
                )
            val calls = showRow(message(), translation = failed)
            tap(onNodeWithText("Retry", useUnmergedTree = true))
            assertEquals(1, calls.translationRetries.size)
            assertEquals(emptyList(), calls.openedThreads)
        }

    @Test
    fun tapOnTheBodyStillOpensTheThread() =
        runRobolectricComposeUiTest {
            val calls = showRow(message(), translation = showTranslation())
            tap(onNodeWithText(Body, substring = true, useUnmergedTree = true))
            assertEquals(listOf(MessageId), calls.openedThreads)
            assertEquals(emptyList(), calls.translationToggles)
        }

    @Test
    fun tapOnTheBodyLineAboveTheTranslationLinkStillOpensTheThread() =
        runRobolectricComposeUiTest {
            // The near-miss slop stays small (8dp): the body text a line above the link is the row's.
            val calls = showRow(message(), translation = showTranslation(), platformTouchTargets = false)
            val link = boundsOf("Show translation")
            val body = boundsOf(Body, substring = true)
            val y = body.bottom - 10f
            check(link.top - y > 8f) { "body $body link $link" }
            tapAt(Offset(link.center.x, y))
            assertEquals(listOf(MessageId), calls.openedThreads)
            assertEquals(emptyList(), calls.translationToggles)
        }

    @Test
    fun tapOnTheTaskChipOpensItsStatusMenuNotTheThread() =
        runRobolectricComposeUiTest {
            val calls = showRow(message().copy(taskId = "task-161", taskNumber = 161, taskStatus = "done"))
            tap(onNodeWithText("#161", substring = true, useUnmergedTree = true))
            assertEquals(1, calls.taskMenus.size)
            assertEquals(emptyList(), calls.openedThreads)
        }

    @Test
    fun aNearMissOnTheTaskChipDoesNotOpenTheThread() =
        runRobolectricComposeUiTest {
            val calls =
                showRow(message().copy(taskId = "task-161", taskNumber = 161, taskStatus = "done"), platformTouchTargets = false)
            val chip = boundsOf("#161", substring = true)
            tapAt(Offset(chip.center.x, chip.bottom + 3f))
            assertEquals(emptyList(), calls.openedThreads)
        }

    @Test
    fun tapOnAReactionTogglesItNotTheThread() =
        runRobolectricComposeUiTest {
            val calls = showRow(message().copy(reactions = listOf(RaftThreadReactionItem(emoji = "👍", count = 2))))
            tap(onNodeWithText("👍", substring = true, useUnmergedTree = true))
            assertEquals(listOf("👍"), calls.reactions)
            assertEquals(emptyList(), calls.openedThreads)
        }

    @Test
    fun aNearMissUnderAReactionTogglesItNotTheThread() =
        runRobolectricComposeUiTest {
            val calls =
                showRow(
                    message().copy(reactions = listOf(RaftThreadReactionItem(emoji = "👍", count = 2))),
                    platformTouchTargets = false,
                )
            val chip = boundsOf("👍", substring = true)
            tapAt(Offset(chip.center.x, chip.bottom + 4f))
            assertEquals(emptyList(), calls.openedThreads)
            assertEquals(listOf("👍"), calls.reactions)
        }

    @Test
    fun tapOnTheRepliesBadgeOpensTheThreadOnce() =
        runRobolectricComposeUiTest {
            val calls = showRow(message().copy(replyCount = 1))
            tap(onNodeWithText("1 reply", substring = true, useUnmergedTree = true))
            assertEquals(listOf(MessageId), calls.openedThreads, "the badge opens the thread, the row adds no second open")
        }

    @Test
    fun tapOnTheSavedBadgeTogglesSaveNotTheThread() =
        runRobolectricComposeUiTest {
            val calls = showRow(message().copy(isSaved = true))
            tap(onNodeWithText("Saved", useUnmergedTree = true))
            assertEquals(1, calls.saves.size)
            assertEquals(emptyList(), calls.openedThreads)
        }

    @Test
    fun tapOnAnAttachmentOpensItNotTheThread() =
        runRobolectricComposeUiTest {
            val calls =
                showRow(
                    message().copy(
                        attachments =
                            listOf(
                                RaftThreadAttachmentItem(
                                    id = "att-1",
                                    name = "release-notes.pdf",
                                    mimeType = "application/pdf",
                                    sizeLabel = "12 KB",
                                    sizeBytes = 12_000L,
                                )
                            )
                    )
                )
            tap(onNodeWithText("release-notes.pdf", substring = true, useUnmergedTree = true))
            assertEquals(listOf("att-1"), calls.attachments)
            assertEquals(emptyList(), calls.openedThreads)
        }

    @Test
    fun tapOnALinkInTheBodyOpensItNotTheThread() =
        runRobolectricComposeUiTest {
            val calls = showRow(message().copy(body = "[docs](https://example.com/docs) and more words"))
            // On the link's first letters: the body's text node spans the whole line.
            onNodeWithText("docs", substring = true, useUnmergedTree = true).performTouchInput {
                click(Offset(left + 6f, centerY))
            }
            waitForIdle()
            assertEquals(listOf("https://example.com/docs"), calls.urls)
            assertEquals(emptyList(), calls.openedThreads)
        }

    private companion object {
        const val MessageId = "5d7e0a11-4980-4980-8980-498049804980"
        const val Body =
            "Do we have any guides that say when we should release a minor version and when a patch one?"

        fun message() =
            RaftThreadMessageItem(
                id = MessageId,
                authorId = "user-tygg",
                authorName = "tygg",
                authorKind = "human",
                avatarLabel = "T",
                timestampLabel = "2026-11-27T02:09:00Z",
                body = Body,
            )

        fun showTranslation() =
            ThreadMessageTranslationUi(
                messageId = MessageId,
                showOriginal = true,
                indicator =
                    ThreadMessageTranslationIndicatorUi(
                        actionLabel = "Show translation",
                        message = "",
                        action = ThreadMessageTranslationIndicatorAction.ToggleOriginal,
                    ),
            )
    }
}
