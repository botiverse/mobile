package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextStyle
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE
import build.raft.app.data.RAFT_APP_LOGIN_MMKV_NAMESPACE
import build.raft.app.data.RAFT_AUTH_SESSION_MMKV_NAMESPACE
import build.raft.app.data.RAFT_DEVICE_STATE_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PENDING_OUTBOX_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PUSH_REGISTRATION_MMKV_NAMESPACE
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadReverseLayout
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadEventHandler
import build.raft.app.thread.ThreadLatestJumpOutcome
import build.raft.app.thread.ThreadLinkedTasksProjection
import build.raft.app.thread.ThreadMessagesList
import build.raft.app.thread.ThreadNewerPageLoadOutcome
import build.raft.app.thread.toThreadTimelineRenderConfig
import build.raft.app.thread.toThreadTimelineSlice
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #wg-mobile-sync:#582 (parity slock#19649): a conversation opened on its newest message (a link to it, an
 * Activity row) follows new messages like one opened at its end. The viewport was anchored on that message for
 * good, so what arrived piled up below the view until the person scrolled.
 *
 * Composes the production [ThreadMessagesList] bottom-up, as [ThreadAgentTypingLineLayoutUiTest] does.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h700dp")
class ThreadFollowAfterFocusUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-follow-after-focus"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        PagerManager.register(livePager)
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        // As ThreadBackToBottomJumpUiTest: the list reads the shared stores.
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        build.raft.app.image.raftInstallImageLoader()
        listOf(
            RAFT_AUTH_SESSION_MMKV_NAMESPACE,
            RaftLocalPreferenceStore.KuiklyNamespace,
            RAFT_PUSH_REGISTRATION_MMKV_NAMESPACE,
            RAFT_PENDING_OUTBOX_MMKV_NAMESPACE,
            RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE,
            RAFT_DEVICE_STATE_MMKV_NAMESPACE,
            RAFT_APP_LOGIN_MMKV_NAMESPACE,
            SharedApiEnvironmentStore.Namespace,
        ).forEach { namespace ->
            val store = InMemoryRaftKeyValueStore()
            RaftSharedKeyValueStoreProvider.installAppScopeFactory(namespace) { store }
        }
    }

    @AfterTest
    fun tearDown() {
        PagerManager.unregister(livePager)
        StringDesc.localeType = previousLocale
        RaftSharedStoreRegistry.clearForTests()
        RaftSharedKeyValueStoreProvider.clearAppScopeFactoryForTests()
    }

    @Test
    fun openedOnItsNewestMessageTheConversationFollowsNewOnes() =
        runRobolectricComposeUiTest {
            val page = page(messages = 10..70, focused = 70)
            val resting = shown(70) ?: error("m70 is not on screen: ${page.log.takeLast(8)}")

            page.arrives(71)
            settle()
            assertRestsAt(resting, shown(71), page, "the first message that arrived")
            page.arrives(72)
            settle()
            assertRestsAt(resting, shown(72), page, "the next one")
        }

    @Test
    fun aReaderWhoScrolledUpFromTheNewestMessageIsNotPulledDown() =
        runRobolectricComposeUiTest {
            val page = page(messages = 10..70, focused = 70)
            onRoot().performTouchInput { swipeDown(startY = top + 10f, endY = bottom - 10f, durationMillis = 1_000) }
            settle()
            val reading = (10..70).mapNotNull { seq -> shown(seq)?.let { seq to it } }.toMap()
            assertTrue(reading.isNotEmpty() && 70 !in reading, "the drag did not leave the newest message: ${reading.keys}")

            page.arrives(71)
            settle()

            assertNull(shown(71), "pulled down to the message that arrived")
            reading.forEach { (seq, was) -> assertRestsAt(was, shown(seq), page, "m$seq, which was being read") }
        }

    @Test
    fun theRestOfAWindowThatStopsAtTheLinkedMessageDoesNotMoveIt() =
        runRobolectricComposeUiTest {
            // The linked message ends what is loaded, but not the conversation.
            val page = page(messages = 10..70, focused = 70, canLoadMoreAfter = true)
            val resting = shown(70) ?: error("m70 is not on screen: ${page.log.takeLast(8)}")

            runOnIdle {
                page.payload =
                    page.payload.copy(messages = page.payload.messages + (71..100).map(::message), canLoadMoreAfter = false)
            }
            settle()

            assertNull(shown(100), "a page of newer messages is not something to follow")
            assertRestsAt(resting, shown(70), page, "the linked message")
        }

    private class Page(payload: RaftThreadScreenPayload) {
        var payload by mutableStateOf(payload)
        val log = java.util.concurrent.CopyOnWriteArrayList<String>()
    }

    private fun ComposeUiTest.page(messages: IntRange, focused: Int, canLoadMoreAfter: Boolean = false): Page {
        val page =
            Page(
                RaftThreadScreenPayload(
                    instanceId = "thread-follow-after-focus",
                    sourceThreadId = "channel-1",
                    streamChannelId = "channel-1",
                    status = "content",
                    messages = messages.map(::message),
                    canLoadMoreAfter = canLoadMoreAfter,
                    focusedMessageId = "m$focused",
                    focusedMessageRequestNonce = 1,
                    canSend = true,
                )
            )
        setContent {
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(livePager),
                LocalThreadReverseLayout provides true,
            ) {
                RaftDesignSystemTheme {
                    Box(Modifier.fillMaxSize()) {
                        val payload = page.payload
                        ThreadMessagesList(
                            threadInstanceKey = payload.instanceId,
                            routeActive = true,
                            hostForeground = true,
                            renderConfig = payload.toThreadTimelineRenderConfig(),
                            messageBodyTextStyle = TextStyle.Default,
                            timelineSlice = payload.toThreadTimelineSlice(),
                            replyMetadataByParentId = emptyMap(),
                            activeReplyDraftParentMessageIds = emptySet(),
                            composerKeyboardInsetDp = 0f,
                            linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()),
                            highlightedMentions = emptySet(),
                            onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                            onLoadNewer = { ThreadNewerPageLoadOutcome.Ignored },
                            onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                            onOpenMember = {},
                            onMentionAuthor = {},
                            onOpenMarkdownTag = { _, _ -> },
                            onOpenMarkdownUrl = {},
                            diagnosticsLogger = { line -> page.log += line },
                        )
                    }
                }
            }
        }
        settle()
        // The focus request is over: placed, and quiet since.
        assertTrue(page.log.any { "thread_focused_anchor_session outcome=consumed" in it }, "still placing m$focused: ${page.log.takeLast(8)}")
        return page
    }

    private fun ComposeUiTest.settle() {
        repeat(2) {
            waitForIdle()
            mainClock.advanceTimeBy(2_000)
        }
        waitForIdle()
    }

    private fun Page.arrives(seq: Int) {
        payload = payload.copy(messages = payload.messages + message(seq))
    }

    /** Where message [seq]'s text is on screen, or null. */
    private fun ComposeUiTest.shown(seq: Int): Rect? =
        onAllNodesWithText(bodyOf(seq), substring = true).fetchSemanticsNodes()
            .map { it.boundsInRoot }
            .filter { it.height > 0f }
            .maxByOrNull { it.bottom }

    private fun assertRestsAt(expected: Rect, actual: Rect?, page: Page, what: String) =
        assertTrue(
            actual != null && kotlin.math.abs(actual.bottom - expected.bottom) <= 0.5f,
            "$what: expected to end at ${expected.bottom}, is $actual ${page.log.filter { "anchor" in it || "viewport_intent" in it }.takeLast(8)}",
        )

    private companion object {
        fun bodyOf(seq: Int) = "Message number $seq."

        fun message(seq: Int) =
            RaftThreadMessageItem(
                id = "m$seq",
                authorId = "u1",
                authorName = "Artin",
                seq = seq.toLong(),
                body = bodyOf(seq),
                timestampLabel = "2026-07-30T0${seq / 60}:${(seq % 60).toString().padStart(2, '0')}:00Z",
            )
    }
}
