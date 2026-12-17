package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextStyle
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.KeyValueChatLayoutPreferenceStore
import build.raft.app.data.RaftEventBus
import build.raft.app.data.RaftResolvedQuotesApi
import build.raft.app.data.RealtimeSubscription
import build.raft.app.data.SharedResolvedQuotesStore
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadInPlaceTextSelectionHost
import build.raft.app.thread.LocalThreadResolvedQuotesStore
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadInPlaceTextSelectionHost
import build.raft.app.thread.ThreadMessageActionSheet
import build.raft.app.thread.ThreadMessageActionSheetSelectTextTag
import build.raft.app.thread.ThreadMessageSelectTextSheetContent
import build.raft.app.thread.ThreadMessageSheetMode
import build.raft.app.thread.ThreadSelectTextModeMarkdownTag
import build.raft.app.thread.ThreadSelectTextModePlainTag
import build.raft.app.thread.ThreadSelectTextModeToggleTag
import build.raft.app.thread.rememberNewMessageMenuEnabled
import build.raft.app.thread.toThreadReplyMetadata
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests for `#proj-mobile:#593`:
 * - Select Text sheet defaults to Plain Text mode, toggles cleanly to Markdown, and copies text in
 *   the active mode (both in [ThreadMessageSelectTextSheetContent] and [ThreadMessageActionSheet]).
 * - Retired "New message menu (Beta)" preference stays forced off at runtime even when previously
 *   enabled in storage.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class ThreadMessageSelectTextSheetUiTest {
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

    private object QuietEventBus : RaftEventBus {
        override fun observe(eventName: String, crossProcess: Boolean, listener: (JsonObject?) -> Unit) = RealtimeSubscription {}

        override fun post(eventName: String, eventData: JsonObject, crossProcess: Boolean, source: String) = Unit
    }

    @Test
    fun selectTextSheetDefaultsToPlainTextTogglesToMarkdownAndCopiesActiveMode() =
        runRobolectricComposeUiTest {
            val markdown = "# Heading\n\nShip **plain** text with `code_block`.\n\n- Item one"
            val expectedPlain = "Heading\n\nShip plain text with code_block.\n\n• Item one"
            val copied = mutableListOf<String>()

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        ThreadMessageSelectTextSheetContent(
                            markdown = markdown,
                            senderName = "Lagoon",
                            timeLabel = "14:53",
                            textStyle = TextStyle.Default,
                            onDismiss = {},
                            onCopy = { copied += it },
                            onQuote = null,
                            inWindow = false,
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithTag(ThreadSelectTextModeToggleTag).assertIsDisplayed()
            onNodeWithTag(ThreadSelectTextModePlainTag).assertIsSelected()
            onNodeWithTag(ThreadSelectTextModeMarkdownTag).assertIsNotSelected()

            onNodeWithText("Copy").performClick()
            waitForIdle()
            assertEquals(listOf(expectedPlain), copied)

            onNodeWithTag(ThreadSelectTextModeMarkdownTag).performClick()
            waitForIdle()
            onNodeWithTag(ThreadSelectTextModeMarkdownTag).assertIsSelected()
            onNodeWithTag(ThreadSelectTextModePlainTag).assertIsNotSelected()

            onNodeWithText("Copy").performClick()
            waitForIdle()
            assertEquals(listOf(expectedPlain, markdown), copied)

            onNodeWithTag(ThreadSelectTextModePlainTag).performClick()
            waitForIdle()
            onNodeWithTag(ThreadSelectTextModePlainTag).assertIsSelected()

            onNodeWithText("Copy").performClick()
            waitForIdle()
            assertEquals(listOf(expectedPlain, markdown, expectedPlain), copied)
        }

    @Test
    fun actionSheetSelectTextSubPageDefaultsToPlainTextAndCopiesActiveMode() =
        runRobolectricComposeUiTest {
            val markdown = "> Quoted line\n> msg=c54e1234\n\nUse **Plain text** by default."
            val expectedPlain = "Quoted line\n\nUse Plain text by default."
            val expectedMarkdown = "> Quoted line\n\nUse **Plain text** by default."
            val copied = mutableListOf<String>()
            val message =
                RaftThreadMessageItem(
                    id = "m-select-mode",
                    authorId = "agent-1",
                    authorName = "Lagoon",
                    seq = 1L,
                    body = markdown,
                    timestampLabel = "2026-12-08T10:00:00Z",
                )

            setContent {
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = false,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = false,
                    showReactionActions = false,
                    showCopyLinkAction = true,
                    showShareMessagesAction = false,
                    showCancelAction = false,
                    showDeleteAction = false,
                    onDismiss = {},
                    onCopyLink = {},
                    onReply = {},
                    onCopy = {},
                    onCopyCustomText = { copied += it },
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = {},
                    initialMode = ThreadMessageSheetMode.SelectText,
                )
            }
            waitForIdle()

            onNodeWithTag(ThreadMessageActionSheetSelectTextTag).assertIsDisplayed()
            onNodeWithTag(ThreadSelectTextModePlainTag).assertIsSelected()
            onNodeWithTag(ThreadSelectTextModeMarkdownTag).assertIsNotSelected()

            onNodeWithText("Copy").performClick()
            waitForIdle()
            assertEquals(listOf(expectedPlain), copied)

            onNodeWithTag(ThreadSelectTextModeMarkdownTag).performClick()
            waitForIdle()
            onNodeWithTag(ThreadSelectTextModeMarkdownTag).assertIsSelected()

            onNodeWithText("Copy").performClick()
            waitForIdle()
            assertEquals(listOf(expectedPlain, expectedMarkdown), copied)
        }

    @Test
    fun retiredNewMessageMenuPreferenceIsAlwaysForcedOffAtRuntime() =
        runRobolectricComposeUiTest {
            val store = KeyValueChatLayoutPreferenceStore(InMemoryRaftKeyValueStore())
            runBlocking { store.saveNewMessageMenuEnabled(true) }
            var observed = true

            setContent {
                observed = rememberNewMessageMenuEnabled(store, QuietEventBus)
            }
            waitForIdle()

            assertFalse(observed, "retired New message menu preference must remain forced off even if stored true")
        }

    @Test
    fun actionSheetSelectTextAndQuoteUseHydratedQuoteWordsInsteadOfBroadcastPlaceholder() =
        runRobolectricComposeUiTest {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val gate = CompletableDeferred<HomeNetworkResponse>()
                val api =
                    object : RaftResolvedQuotesApi {
                        override suspend fun resolvedQuotes(serverId: String, messageId: String): HomeNetworkResponse =
                            gate.await()
                    }
                val store = SharedResolvedQuotesStore(api = api, scope = scope)
                val messageId = "91c2b8aa-2222-4222-8222-222222222222"
                val broadcastBody = "> (quoted message unavailable)\n> msg=54a733de\n\nLive reply."
                val hydratedBody = "> Original quoted words\n> msg=54a733de\n\nLive reply."
                val message =
                    RaftThreadMessageItem(
                        id = messageId,
                        authorId = "u-bob",
                        authorName = "Bob",
                        authorKind = "user",
                        seq = 1L,
                        body = broadcastBody,
                        timestampLabel = "2026-12-17T12:00:00Z",
                    )
                val copied = mutableListOf<String>()
                val quotedInserts = mutableListOf<ThreadComposerQuoteInsert>()
                val selectionHost =
                    ThreadInPlaceTextSelectionHost(enabled = true, copyText = {}).apply {
                        insertQuoteIntoComposer = { quotedInserts += it }
                    }

                // Request starts before sheet mounts; completes while sheet is open.
                store.request("server-1", messageId, broadcastBody)

                setContent {
                    CompositionLocalProvider(
                        LocalThreadResolvedQuotesStore provides store,
                        LocalThreadViewerServerId provides "server-1",
                        LocalThreadInPlaceTextSelectionHost provides selectionHost,
                    ) {
                        ThreadMessageActionSheet(
                            message = message,
                            replyMetadata = message.toThreadReplyMetadata(),
                            messageBodyTextStyle = TextStyle.Default,
                            showReplyAction = false,
                            showSaveAction = true,
                            showFollowAction = false,
                            showTaskStatusAction = false,
                            showConvertToTaskAction = false,
                            showReactionActions = false,
                            showCopyLinkAction = true,
                            showShareMessagesAction = false,
                            showCancelAction = false,
                            showDeleteAction = false,
                            onDismiss = {},
                            onCopyLink = {},
                            onReply = {},
                            onCopy = {},
                            onCopyCustomText = { copied += it },
                            onShareMessages = {},
                            onSave = {},
                            onFollowThread = {},
                            onUnfollowThread = {},
                            onReact = {},
                            onTaskStatusChange = {},
                            onConvertToTask = {},
                            onCancel = {},
                            onDelete = {},
                            initialMode = ThreadMessageSheetMode.SelectText,
                        )
                    }
                }
                waitForIdle()

                gate.complete(
                    HomeNetworkResponse(
                        200,
                        """{"resolvedQuotes":{"0":{"messageId":"54a733de-0001-4000-8000-000000000001","shortId":"54a733de","author":{"name":"Alice","type":"user"},"createdAt":"2026-11-22T08:00:00.000Z","isPartial":false}},"quoteStatuses":{},"content":"${hydratedBody.replace("\n", "\\n")}"}""",
                    )
                )
                waitForIdle()

                // Plain text Copy strips `> msg=` and carries hydrated original words, never the broadcast placeholder.
                onNodeWithText("Copy").performClick()
                waitForIdle()
                assertEquals(listOf("Original quoted words\n\nLive reply."), copied)

                // Markdown Copy carries hydrated original words without `> msg=`.
                onNodeWithTag(ThreadSelectTextModeMarkdownTag).performClick()
                waitForIdle()
                onNodeWithText("Copy").performClick()
                waitForIdle()
                assertEquals(
                    listOf("Original quoted words\n\nLive reply.", "> Original quoted words\n\nLive reply."),
                    copied,
                )

                // Quote from Select Text never leaks the broadcast placeholder.
                onNodeWithText("Quote").performClick()
                waitForIdle()
                assertEquals(1, quotedInserts.size)
                val insertedQuote = assertNotNull(quotedInserts.single().quote)
                assertEquals("Live reply.", insertedQuote.excerpt)
                assertTrue(quotedInserts.single().fallbackMarkdown.contains("Original quoted words"))
                assertFalse(quotedInserts.single().fallbackMarkdown.contains("(quoted message unavailable)"))
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun actionSheetMenuQuoteOnQuoteOnlyLiveBroadcastUsesHydratedWords() =
        runRobolectricComposeUiTest {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val api =
                    object : RaftResolvedQuotesApi {
                        override suspend fun resolvedQuotes(serverId: String, messageId: String): HomeNetworkResponse =
                            HomeNetworkResponse(
                                200,
                                """{"resolvedQuotes":{"0":{"messageId":"54a733de-0001-4000-8000-000000000001","shortId":"54a733de","author":{"name":"Alice","type":"user"},"createdAt":"2026-11-22T08:00:00.000Z","isPartial":false}},"quoteStatuses":{},"content":"> Original quoted words\n> msg=54a733de"}""",
                            )
                    }
                val store = SharedResolvedQuotesStore(api = api, scope = scope)
                val messageId = "91c2b8aa-3333-4333-8333-333333333333"
                val broadcastBody = "> (quoted message unavailable)\n> msg=54a733de"
                store.request("server-1", messageId, broadcastBody)
                val message =
                    RaftThreadMessageItem(
                        id = messageId,
                        authorId = "u-bob",
                        authorName = "Bob",
                        authorKind = "user",
                        seq = 1L,
                        body = broadcastBody,
                        timestampLabel = "2026-12-17T12:00:00Z",
                    )
                val quotedInserts = mutableListOf<ThreadComposerQuoteInsert>()
                val selectionHost =
                    ThreadInPlaceTextSelectionHost(enabled = true, copyText = {}).apply {
                        insertQuoteIntoComposer = { quotedInserts += it }
                    }

                setContent {
                    CompositionLocalProvider(
                        LocalThreadResolvedQuotesStore provides store,
                        LocalThreadViewerServerId provides "server-1",
                        LocalThreadInPlaceTextSelectionHost provides selectionHost,
                    ) {
                        ThreadMessageActionSheet(
                            message = message,
                            replyMetadata = message.toThreadReplyMetadata(),
                            messageBodyTextStyle = TextStyle.Default,
                            showReplyAction = false,
                            showSaveAction = true,
                            showFollowAction = false,
                            showTaskStatusAction = false,
                            showConvertToTaskAction = false,
                            showReactionActions = false,
                            showCopyLinkAction = true,
                            showShareMessagesAction = false,
                            showCancelAction = false,
                            showDeleteAction = false,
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
                            initialMode = ThreadMessageSheetMode.Actions,
                        )
                    }
                }
                waitForIdle()

                onNodeWithText("Quote").performClick()
                waitForIdle()
                assertEquals(1, quotedInserts.size)
                val insertedQuote = assertNotNull(quotedInserts.single().quote)
                assertTrue(insertedQuote.excerpt.contains("Original quoted words"), "excerpt=${insertedQuote.excerpt}")
                assertFalse(insertedQuote.excerpt.contains("(quoted message unavailable)"))
            } finally {
                scope.cancel()
            }
        }
}
