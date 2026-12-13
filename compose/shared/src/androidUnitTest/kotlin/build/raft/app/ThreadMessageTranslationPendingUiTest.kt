package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.SharedMessageTranslationEntry
import build.raft.app.data.SharedMessageTranslationSettings
import build.raft.app.data.SharedMessageTranslationState
import build.raft.app.data.SharedMessageTranslationStatus
import build.raft.app.data.TranslationDisplayPreference
import build.raft.app.data.TranslationModePreference
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadEventHandler
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.ThreadMessageTranslationUi
import build.raft.app.thread.ThreadOriginCard
import build.raft.app.thread.ThreadTranslationPendingIndicatorDelayMillis
import build.raft.app.thread.raftMessageBodyTextStyle
import build.raft.app.thread.resolveThreadMessageTranslationUi
import build.raft.app.thread.toThreadTimelineRenderConfig
import build.raft.app.thread.toThreadTimelineSlice
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #228 (artin):
 * 1. While a translation is in flight, the original message text stays visible (no skeleton bars),
 *    and the "Translating…" status line shows only after [ThreadTranslationPendingIndicatorDelayMillis]
 *    so fast or cached translations never flash a loading indicator.
 * 2. On a reply thread page, [ThreadOriginCard] renders the root message's translated body and
 *    "Show original" / "Retry" status actions like any other message row.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h800dp-mdpi")
class ThreadMessageTranslationPendingUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val settings =
        SharedMessageTranslationSettings(
            loaded = true,
            serverId = "server-1",
            serverTranslationEnabled = true,
            providerAvailable = true,
            translationMode = TranslationModePreference.Automatic,
            effectiveLanguage = "en",
            preferredTranslationDisplay = TranslationDisplayPreference.Translated,
        )

    private fun message(id: String, body: String) =
        RaftThreadMessageItem(
            id = id,
            authorId = "user-alice",
            authorName = "Alice",
            authorKind = "human",
            avatarLabel = "A",
            timestampLabel = "2026-12-13T15:00:00Z",
            body = body,
        )

    private fun ComposeUiTest.hasText(text: String): Boolean =
        onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.settleFrames() {
        repeat(2) {
            Snapshot.sendApplyNotifications()
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
    }

    @Test
    fun pendingTranslationKeepsOriginalVisibleAndRevealsIndicatorOnlyAfterDelay() = runRobolectricComposeUiTest {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val item = message("m1", "发布清单已经可以审阅了。")
        var translation by mutableStateOf<ThreadMessageTranslationUi?>(null)
        mainClock.autoAdvance = false
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftSpinnerStillStep provides 0,
            ) {
                RaftDesignSystemTheme {
                    Column(Modifier.width(390.dp).testTag("row")) {
                        ThreadMessageCard(
                            message = item,
                            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                            timestampLabel = "3:00 PM",
                            showReactionAddAction = false,
                            onShowActions = {},
                            onOpenMember = {},
                            onOpenThread = {},
                            onOpenTask = {},
                            onOpenTaskStatusMenu = {},
                            onToggleReaction = {},
                            onOpenAttachment = {},
                            onOpenMarkdownTag = { _, _ -> },
                            onOpenMarkdownUrl = {},
                            translation = translation,
                        )
                    }
                }
            }
        }
        settleFrames()
        val untranslatedHeight = onNodeWithTag("row").fetchSemanticsNode().size.height
        assertTrue(hasText(item.body), "original message body is shown")
        assertEquals(false, hasText("Translating…"))

        translation =
            resolveThreadMessageTranslationUi(
                item,
                SharedMessageTranslationState(
                    settings = settings,
                    entries =
                        mapOf(
                            item.id to
                                SharedMessageTranslationEntry(
                                    messageId = item.id,
                                    status = SharedMessageTranslationStatus.Pending,
                                    originalContent = item.body,
                                )
                        ),
                ),
            )
        settleFrames()
        assertTrue(hasText(item.body), "original body stays readable while translation is in flight")
        assertEquals(false, hasText("Translating…"), "pending line stays hidden at 0ms")
        assertEquals(untranslatedHeight, onNodeWithTag("row").fetchSemanticsNode().size.height)

        mainClock.advanceTimeBy(180L)
        settleFrames()
        assertTrue(hasText(item.body))
        assertEquals(false, hasText("Translating…"), "pending line stays hidden before 300ms")

        mainClock.advanceTimeBy(120L)
        settleFrames()
        assertTrue(hasText(item.body), "original body remains visible once pending line appears")
        assertTrue(hasText("Translating…"), "pending line appears once the 300ms delay elapses")
    }

    @Test
    fun fastTranslationUnderDelaySwapsToTranslatedWithoutFlashingPending() = runRobolectricComposeUiTest {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val item = message("m2", "周四下午四点评审。")
        val pendingUi =
            resolveThreadMessageTranslationUi(
                item,
                SharedMessageTranslationState(
                    settings = settings,
                    entries =
                        mapOf(
                            item.id to
                                SharedMessageTranslationEntry(
                                    messageId = item.id,
                                    status = SharedMessageTranslationStatus.Pending,
                                    originalContent = item.body,
                                )
                        ),
                ),
            )
        val translatedUi =
            resolveThreadMessageTranslationUi(
                item,
                SharedMessageTranslationState(
                    settings = settings,
                    entries =
                        mapOf(
                            item.id to
                                SharedMessageTranslationEntry(
                                    messageId = item.id,
                                    status = SharedMessageTranslationStatus.Translated,
                                    translatedContent = "Review on Thursday at 4 PM.",
                                    originalContent = item.body,
                                )
                        ),
                ),
            )
        var translation by mutableStateOf(pendingUi)
        mainClock.autoAdvance = false
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftSpinnerStillStep provides 0,
            ) {
                RaftDesignSystemTheme {
                    Column(Modifier.width(390.dp)) {
                        ThreadMessageCard(
                            message = item,
                            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                            timestampLabel = "3:01 PM",
                            showReactionAddAction = false,
                            onShowActions = {},
                            onOpenMember = {},
                            onOpenThread = {},
                            onOpenTask = {},
                            onOpenTaskStatusMenu = {},
                            onToggleReaction = {},
                            onOpenAttachment = {},
                            onOpenMarkdownTag = { _, _ -> },
                            onOpenMarkdownUrl = {},
                            translation = translation,
                        )
                    }
                }
            }
        }
        settleFrames()
        mainClock.advanceTimeBy(120L)
        settleFrames()
        assertEquals(false, hasText("Translating…"))

        translation = translatedUi
        settleFrames()
        assertTrue(hasText("Review on Thursday at 4 PM."))
        assertTrue(hasText("Show original"))
        assertEquals(false, hasText("Translating…"))

        mainClock.advanceTimeBy(ThreadTranslationPendingIndicatorDelayMillis)
        settleFrames()
        assertEquals(false, hasText("Translating…"))
    }

    @Test
    fun threadOriginCardRendersTranslatedRootAndWiresShowOriginalAndRetry() = runRobolectricComposeUiTest {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val root = message("root-1", "这个发布可以周四上线吗？")
        val payload =
            RaftThreadScreenPayload(
                status = "ready",
                surfaceKind = "thread",
                originStatus = "ready",
                originMessage = root,
            )
        var entry by
            mutableStateOf(
                SharedMessageTranslationEntry(
                    messageId = root.id,
                    status = SharedMessageTranslationStatus.Translated,
                    translatedContent = "Can this release ship on Thursday?",
                    originalContent = root.body,
                )
            )
        var toggleCalls = 0
        var retryCalls = 0
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftSpinnerStillStep provides 0,
            ) {
                RaftDesignSystemTheme {
                    Column(Modifier.width(390.dp)) {
                        val translationUi =
                            resolveThreadMessageTranslationUi(
                                root,
                                SharedMessageTranslationState(settings = settings, entries = mapOf(root.id to entry)),
                            )
                        ThreadOriginCard(
                            renderConfig = payload.toThreadTimelineRenderConfig(),
                            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                            timelineSlice = payload.toThreadTimelineSlice(),
                            highlightedMentions = emptySet(),
                            onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                            onOpenMember = {},
                            onShowActions = { _, _ -> },
                            onOpenTaskStatusMenu = { _, _ -> },
                            onMentionAuthor = {},
                            onOpenMarkdownTag = { _, _ -> },
                            onOpenMarkdownUrl = {},
                            translation = translationUi,
                            onToggleTranslationOriginal = {
                                toggleCalls += 1
                                entry = entry.copy(showOriginal = !(translationUi?.showOriginal ?: false))
                            },
                            onRetryTranslation = { retryCalls += 1 },
                        )
                    }
                }
            }
        }
        waitForIdle()
        assertTrue(hasText("Can this release ship on Thursday?"))
        assertTrue(hasText("Show original"))

        onNodeWithText("Show original", useUnmergedTree = true).performTouchInput { click(center) }
        waitForIdle()
        assertEquals(1, toggleCalls)
        assertTrue(hasText(root.body))
        assertTrue(hasText("Show translation"))

        entry =
            SharedMessageTranslationEntry(
                messageId = root.id,
                status = SharedMessageTranslationStatus.Failed,
                reason = "provider",
                originalContent = root.body,
            )
        waitForIdle()
        assertTrue(hasText("Translation unavailable"))
        onNodeWithText("Retry", useUnmergedTree = true).performTouchInput { click(center) }
        waitForIdle()
        assertEquals(1, retryCalls)
    }
}
