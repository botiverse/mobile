package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.KeyValueChatLayoutPreferenceStore
import build.raft.app.data.RaftDisplayPreferenceRuntime
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftLongMessageCollapsePreferenceRevision
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.markdown.RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG
import build.raft.app.markdown.RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.app.thread.LocalRaftCodeBlockCollapseHost
import build.raft.app.thread.RAFT_LONG_MESSAGE_STICKY_COLLAPSE_BAR_TAG
import build.raft.app.thread.RAFT_LONG_MESSAGE_STICKY_COLLAPSE_BUTTON_TAG
import build.raft.app.thread.RAFT_LONG_MESSAGE_TOGGLE_TAG
import build.raft.app.thread.RaftLongMessageCollapseController
import build.raft.app.thread.RaftLongMessageCollapsibleBody
import build.raft.app.thread.RaftLongMessageFadeDrawMode
import build.raft.app.thread.ThreadAgentTypingLineHeight
import build.raft.app.thread.ThreadListViewport
import build.raft.app.thread.ThreadQuoteReplyBody
import build.raft.app.thread.ThreadStickyCollapseBarOverlay
import build.raft.app.thread.raftLongMessageCollapseViewport
import build.raft.app.thread.rememberLongMessageAutoFoldEnabled
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownFitWidth
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
class ThreadLongMessageAutoFoldUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class MemoryStore : SharedPreferenceStore {
        val values = mutableMapOf<String, String?>()
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String?) {
            values[key] = value
        }
    }

    private val store = MemoryStore()
    private lateinit var kvStore: InMemoryRaftKeyValueStore
    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-long-message-auto-fold-ui-test"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    @BeforeTest
    fun setUp() {
        kvStore = InMemoryRaftKeyValueStore()
        RaftSharedKeyValueStoreProvider.installAppScopeFactory(RaftLocalPreferenceStore.KuiklyNamespace) { kvStore }
        RaftDisplayPreferenceRuntime.resetForTest(store)
        RaftLongMessageCollapsePreferenceRevision.bump()
        PagerManager.register(livePager)
    }

    @AfterTest
    fun tearDown() {
        PagerManager.unregister(livePager)
        RaftDisplayPreferenceRuntime.resetForTest(null)
        RaftSharedKeyValueStoreProvider.clearAppScopeFactoryForTests()
        RaftLongMessageCollapsePreferenceRevision.bump()
    }

    private fun tallCodeMarkdown(lines: Int = 60): String =
        buildString {
            append("```kotlin\n")
            for (i in 1..lines) {
                append("val line").append(i).append(" = ").append(i).append('\n')
            }
            append("```")
        }

    @Test
    fun chatCodeBlockFoldsAt360dpSuppressesOuterFoldAndShowsStickyCollapseBar() =
        runRobolectricComposeUiTest {
            val codeMarkdown = "Intro line\n\n" + tallCodeMarkdown(60)
            val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = true, initialCompactMode = false)

            setContent {
                val pager = remember { livePager }
                val rawListState = rememberLazyListState()
                val listState = remember(rawListState) { ThreadListViewport(rawListState, reverse = false) }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                            LazyColumn(
                                state = rawListState,
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .onPlaced { controller.onViewportPlaced(it) }
                                        .raftLongMessageCollapseViewport(
                                            controller = controller,
                                            verticalContentPaddingPx = 0,
                                            autoFoldEnabled = true,
                                            compactMode = false,
                                        ),
                            ) {
                                item(key = "msg-code") {
                                    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                                        RaftLongMessageCollapsibleBody(
                                            controller = controller,
                                            messageId = "msg-code",
                                            contentKey = "msg-code:v1",
                                            alignEnd = false,
                                            onToggle = {
                                                controller.setExpanded("msg-code", !controller.isExpanded("msg-code"))
                                            },
                                        ) {
                                            RaftMarkdownBody(
                                                body = codeMarkdown,
                                                isTagValid = { false },
                                            )
                                        }
                                    }
                                }
                            }
                            ThreadStickyCollapseBarOverlay(
                                controller = controller,
                                listState = listState,
                                shareSelectionCaptureActive = false,
                                agentTypingLineShown = false,
                                bottomLineHeight = ThreadAgentTypingLineHeight,
                            )
                        }
                    }
                }
            }

            waitForIdle()
            // Code block folds independently at 360dp; enclosing message (< 600dp with folded block) shows no outer toggle.
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).assertCountEquals(1)
            onAllNodesWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertCountEquals(0)
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).assertTextEquals("Show all 60 lines")
            val collapsedBounds = onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG).getUnclippedBoundsInRoot()
            val collapsedHeightDp = (collapsedBounds.bottom - collapsedBounds.top).value
            assertTrue(collapsedHeightDp <= 370f, "expected collapsed code surface <= 370dp, was $collapsedHeightDp")

            // Expanding the code block grows it past 600dp, suppresses outer auto-fold (still 0 outer toggles),
            // and pins the viewport-bottom opaque Collapse bar while the expanded block extends past viewport bottom.
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).performClick()
            waitForIdle()
            onAllNodesWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertCountEquals(0)
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).assertTextEquals("Collapse")
            val expandedBounds = onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG).getUnclippedBoundsInRoot()
            val expandedHeightDp = (expandedBounds.bottom - expandedBounds.top).value
            assertTrue(expandedHeightDp > 900f, "expected expanded code block > 900dp, was $expandedHeightDp")
            onAllNodesWithTag(RAFT_LONG_MESSAGE_STICKY_COLLAPSE_BAR_TAG).assertCountEquals(1)
            onNodeWithTag(RAFT_LONG_MESSAGE_STICKY_COLLAPSE_BUTTON_TAG).assertTextEquals("Collapse")

            // Tapping the bottom pinned Collapse button collapses the code block and hides the pinned bar.
            onNodeWithTag(RAFT_LONG_MESSAGE_STICKY_COLLAPSE_BUTTON_TAG).performClick()
            waitForIdle()
            onAllNodesWithTag(RAFT_LONG_MESSAGE_STICKY_COLLAPSE_BAR_TAG).assertCountEquals(0)
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).assertTextEquals("Show all 60 lines")
        }

    @Test
    fun twoIdenticalCodeBlocksKeepIndependentStateAndOuterCollapseCollapsesBoth() =
        runRobolectricComposeUiTest {
            val block = tallCodeMarkdown(40)
            val prose = (1..45).joinToString("\n\n") { "Paragraph $it with enough text to exceed six hundred dp." }
            val body = "$block\n\n$block\n\n$prose"
            val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = true, initialCompactMode = false)

            setContent {
                val pager = remember { livePager }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(RaftColor.Canvas)
                                .raftLongMessageCollapseViewport(
                                    controller = controller,
                                    verticalContentPaddingPx = 0,
                                    autoFoldEnabled = true,
                                    compactMode = false,
                                )
                        ) {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                RaftLongMessageCollapsibleBody(
                                    controller = controller,
                                    messageId = "msg-two",
                                    contentKey = "msg-two:v1",
                                    alignEnd = false,
                                    onToggle = {
                                        controller.setExpanded("msg-two", !controller.isExpanded("msg-two"))
                                    },
                                    onCodeBlockExpand = { outerWasCollapsed, _ ->
                                        if (outerWasCollapsed) controller.setExpanded("msg-two", true)
                                    },
                                ) {
                                    RaftMarkdownBody(body = body, isTagValid = { false })
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            // Expand the first code block while the outer message is collapsed: outer expands too,
            // while the second identical code block stays collapsed independently.
            onNodeWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertTextEquals("Show more")
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG)[0].performScrollTo().performClick()
            waitForIdle()
            assertTrue(controller.isExpanded("msg-two"))
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).assertCountEquals(2)
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG)[0].assertTextEquals("Collapse")
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG)[1].assertTextEquals("Show all 40 lines")

            // Collapsing outer message synchronously collapses the expanded inner code block too.
            onNodeWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).performScrollTo().assertTextEquals("Collapse").performClick()
            waitForIdle()
            onNodeWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).performScrollTo().assertTextEquals("Show more")
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG)[0].assertTextEquals("Show all 40 lines")
        }

    @Test
    fun flagOffDisablesCodeBlockFoldAndKeepsShowLessLabel() =
        runRobolectricComposeUiTest {
            val codeMarkdown = tallCodeMarkdown(60)
            val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = false, initialCompactMode = true)

            setContent {
                val pager = remember { livePager }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(RaftColor.Canvas)
                                .raftLongMessageCollapseViewport(
                                    controller = controller,
                                    verticalContentPaddingPx = 0,
                                    autoFoldEnabled = false,
                                    compactMode = true,
                                )
                        ) {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                // Inside chat with flag OFF: no code-block fold, legacy outer Show more / Show less.
                                RaftLongMessageCollapsibleBody(
                                    controller = controller,
                                    messageId = "msg-legacy",
                                    contentKey = "msg-legacy:v1",
                                    alignEnd = false,
                                    onToggle = {
                                        controller.setExpanded("msg-legacy", !controller.isExpanded("msg-legacy"))
                                    },
                                ) {
                                    RaftMarkdownBody(body = codeMarkdown, isTagValid = { false })
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).assertCountEquals(0)
            onNodeWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).performScrollTo().assertTextEquals("Show more").performClick()
            waitForIdle()
            onNodeWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).performScrollTo().assertTextEquals("Show less")
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).assertCountEquals(0)
        }

    @Test
    fun nonChatHostFitWidthBlockquoteShortCodeAndDegradedQuoteNeverFalselyFold() =
        runRobolectricComposeUiTest {
            val tallCode = tallCodeMarkdown(60)
            val shortBlockquoteCode = "> ```kotlin\n> val ok = 1\n> ```"
            val degradedQuoteBody =
                buildString {
                    append("> ```kotlin\n")
                    for (i in 1..60) {
                        append("> val quoted").append(i).append(" = ").append(i).append('\n')
                    }
                    append("> ```\n")
                    append("> msg=deadbeef")
                }
            val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = true, initialCompactMode = false)

            setContent {
                val pager = remember { livePager }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(RaftColor.Canvas)
                                .raftLongMessageCollapseViewport(
                                    controller = controller,
                                    verticalContentPaddingPx = 0,
                                    autoFoldEnabled = true,
                                    compactMode = false,
                                )
                        ) {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                RaftLongMessageCollapsibleBody(
                                    controller = controller,
                                    messageId = "msg-isolated",
                                    contentKey = "msg-isolated:v1",
                                    alignEnd = false,
                                    onToggle = {
                                        controller.setExpanded("msg-isolated", !controller.isExpanded("msg-isolated"))
                                    },
                                ) {
                                    Column {
                                        // 1-line code block inside MarkdownBlockQuote: intrinsic pass must not corrupt overflow.
                                        RaftMarkdownBody(body = shortBlockquoteCode, isTagValid = { false })
                                        // Degraded quote reply with a 60-line code block must isolate LocalRaftCodeBlockCollapseHost to null.
                                        ThreadQuoteReplyBody(
                                            messageId = "msg-isolated",
                                            body = degradedQuoteBody,
                                            resolvedQuotes = null,
                                            onJumpToQuotedMessage = null,
                                        ) { segment ->
                                            RaftMarkdownBody(body = segment, isTagValid = { false })
                                        }
                                        // Explicit null host (e.g. quote chip / app card) under autoFoldEnabled=true.
                                        CompositionLocalProvider(LocalRaftCodeBlockCollapseHost provides null) {
                                            Box(Modifier.testTag("outside-chat-code")) {
                                                RaftMarkdownBody(body = tallCode, isTagValid = { false })
                                            }
                                        }
                                        // fitWidth=true (e.g. share capture / print preview) under autoFoldEnabled=true.
                                        CompositionLocalProvider(LocalRaftMarkdownFitWidth provides true) {
                                            RaftMarkdownBody(body = tallCode, isTagValid = { false })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).assertCountEquals(0)
        }

    @Test
    fun hysteresisBandMessageDoesNotSpuriouslyCollapseAfterInnerCodeBlockCloses() =
        runRobolectricComposeUiTest {
            val codeMarkdown = tallCodeMarkdown(60)
            val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = true, initialCompactMode = false)

            setContent {
                val pager = remember { livePager }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(RaftColor.Canvas)
                                .raftLongMessageCollapseViewport(
                                    controller = controller,
                                    verticalContentPaddingPx = 0,
                                    autoFoldEnabled = true,
                                    compactMode = false,
                                )
                        ) {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                RaftLongMessageCollapsibleBody(
                                    controller = controller,
                                    messageId = "msg-hyst",
                                    contentKey = "msg-hyst:v1",
                                    alignEnd = false,
                                    onToggle = {
                                        controller.setExpanded("msg-hyst", !controller.isExpanded("msg-hyst"))
                                    },
                                ) {
                                    Column {
                                        // 220dp + ~360dp collapsed code block + 28dp toggle + 16dp inset ~= 624dp
                                        // (strictly inside the 600..648dp hysteresis band).
                                        Spacer(Modifier.height(220.dp))
                                        RaftMarkdownBody(body = codeMarkdown, isTagValid = { false })
                                    }
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            onAllNodesWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertCountEquals(0)
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).performScrollTo().assertTextEquals("Show all 60 lines").performClick()
            waitForIdle()
            // Still suppressed while expanded.
            onAllNodesWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertCountEquals(0)
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).performScrollTo().assertTextEquals("Collapse").performClick()
            waitForIdle()
            // Must NOT latch collapsible and fold to hide ~24dp after inner code block closes.
            onAllNodesWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertCountEquals(0)
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).performScrollTo().assertTextEquals("Show all 60 lines")
        }

    @Test
    fun lazyColumnScrollOffAndBackPreservesExpandedCodeBlockSuppression() =
        runRobolectricComposeUiTest {
            val codeMarkdown = "Intro line\n\n" + tallCodeMarkdown(60)
            val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = true, initialCompactMode = false)
            lateinit var lazyState: LazyListState

            setContent {
                val pager = remember { livePager }
                lazyState = rememberLazyListState()
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                            LazyColumn(
                                state = lazyState,
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .onPlaced { controller.onViewportPlaced(it) }
                                        .raftLongMessageCollapseViewport(
                                            controller = controller,
                                            verticalContentPaddingPx = 0,
                                            autoFoldEnabled = true,
                                            compactMode = false,
                                        ),
                            ) {
                                item(key = "msg-recycle") {
                                    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                                        RaftLongMessageCollapsibleBody(
                                            controller = controller,
                                            messageId = "msg-recycle",
                                            contentKey = "msg-recycle:v1",
                                            alignEnd = false,
                                            onToggle = {
                                                controller.setExpanded("msg-recycle", !controller.isExpanded("msg-recycle"))
                                            },
                                        ) {
                                            RaftMarkdownBody(body = codeMarkdown, isTagValid = { false })
                                        }
                                    }
                                }
                                items(25, key = { "filler-$it" }) {
                                    Spacer(Modifier.fillMaxWidth().height(120.dp))
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).performClick()
            waitForIdle()
            onAllNodesWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertCountEquals(0)

            // Scroll far away so msg-recycle leaves LazyColumn composition, then scroll back to item 0.
            runOnIdle { lazyState.requestScrollToItem(24) }
            waitForIdle()
            runOnIdle { lazyState.requestScrollToItem(0) }
            waitForIdle()

            // Outer suppression must survive scroll-back without collapsing the row to 600dp.
            onAllNodesWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertCountEquals(0)
            val restoredBounds = onNodeWithTag(RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG).getUnclippedBoundsInRoot()
            val restoredHeightDp = (restoredBounds.bottom - restoredBounds.top).value
            assertTrue(restoredHeightDp > 900f, "expected expanded code block > 900dp after scroll-back, was $restoredHeightDp")
        }

    @Test
    fun appearancePreferenceDefaultsOffAndReactivelyDrivesAutoFoldWithoutServerFlags() =
        runRobolectricComposeUiTest {
            val prose = (1..45).joinToString("\n\n") { "Paragraph $it with enough text to exceed six hundred dp." }
            val body = tallCodeMarkdown(60) + "\n\n" + prose
            val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = false, initialCompactMode = false)
            var observedAutoFold = true

            setContent {
                val pager = remember { livePager }
                val autoFoldEnabled = rememberLongMessageAutoFoldEnabled()
                observedAutoFold = autoFoldEnabled
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(RaftColor.Canvas)
                                .raftLongMessageCollapseViewport(
                                    controller = controller,
                                    verticalContentPaddingPx = 0,
                                    autoFoldEnabled = autoFoldEnabled,
                                    compactMode = false,
                                )
                        ) {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                RaftLongMessageCollapsibleBody(
                                    controller = controller.takeIf { autoFoldEnabled },
                                    messageId = "msg-pref",
                                    contentKey = "msg-pref:v1",
                                    alignEnd = false,
                                    fadeBackgroundColor = RaftColor.Canvas,
                                    onToggle = {
                                        controller.setExpanded("msg-pref", !controller.isExpanded("msg-pref"))
                                    },
                                ) {
                                    RaftMarkdownBody(body = body, isTagValid = { false })
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            // Default OFF: zero folding, zero toggles, zero fade Paint allocated.
            assertFalse(observedAutoFold)
            onAllNodesWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertCountEquals(0)
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).assertCountEquals(0)
            assertFalse(controller.hasFadePaintAllocatedForTest())

            // Turning Appearance "Fold long messages" ON reactively activates 600dp body + 360dp code block fold.
            runOnIdle {
                runBlocking {
                    KeyValueChatLayoutPreferenceStore(raftSharedPreferenceStore()).saveLongMessageCollapseEnabled(true)
                }
            }
            waitForIdle()
            assertTrue(observedAutoFold)
            onAllNodesWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertCountEquals(1)
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).assertCountEquals(1)
            // Force a draw pass so drawWithContent executes on both collapsed body and code block.
            onRoot().captureToImage()
            // Opaque backdrop scrim path used on both body and code block -> zero saveLayer / Paint allocations.
            assertEquals(RaftLongMessageFadeDrawMode.OpaqueScrim, controller.lastBodyFadeDrawModeForTest)
            assertNull(controller.lastBodyFadeSaveLayerRectForTest)
            assertFalse(controller.hasFadePaintAllocatedForTest())

            // Turning Appearance back OFF disables auto-fold cleanly.
            runOnIdle {
                runBlocking {
                    KeyValueChatLayoutPreferenceStore(raftSharedPreferenceStore()).saveLongMessageCollapseEnabled(false)
                }
            }
            waitForIdle()
            assertFalse(observedAutoFold)
            onAllNodesWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertCountEquals(0)
            onAllNodesWithTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG).assertCountEquals(0)
        }

    @Test
    fun collapsedBodyNullFadeBackgroundFallsBackToBottomStripSaveLayerOnly() =
        runRobolectricComposeUiTest {
            val prose = (1..45).joinToString("\n\n") { "Paragraph $it with enough text to exceed six hundred dp." }
            val controller = RaftLongMessageCollapseController(initialAutoFoldEnabled = true, initialCompactMode = false)

            setContent {
                val pager = remember { livePager }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(RaftColor.Canvas)
                                .raftLongMessageCollapseViewport(
                                    controller = controller,
                                    verticalContentPaddingPx = 0,
                                    autoFoldEnabled = true,
                                    compactMode = false,
                                )
                        ) {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                RaftLongMessageCollapsibleBody(
                                    controller = controller,
                                    messageId = "msg-fallback",
                                    contentKey = "msg-fallback:v1",
                                    alignEnd = false,
                                    fadeBackgroundColor = null,
                                    onToggle = {
                                        controller.setExpanded("msg-fallback", !controller.isExpanded("msg-fallback"))
                                    },
                                ) {
                                    RaftMarkdownBody(body = prose, isTagValid = { false })
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            onAllNodesWithTag(RAFT_LONG_MESSAGE_TOGGLE_TAG).assertCountEquals(1)
            // Force a draw pass so drawWithContent executes the strip-only saveLayer fallback.
            onRoot().captureToImage()
            assertEquals(RaftLongMessageFadeDrawMode.StripSaveLayer, controller.lastBodyFadeDrawModeForTest)
            assertTrue(controller.hasFadePaintAllocatedForTest())
            val stripRect = assertNotNull(controller.lastBodyFadeSaveLayerRectForTest)
            // saveLayer must ONLY cover the bottom fade strip (48dp), never 0..height (600dp).
            assertTrue(stripRect.top > 0f, "strip saveLayer must start below top, was $stripRect")
            assertTrue(stripRect.height < controller.thresholdPx * 0.25f, "strip saveLayer must be a small bottom band, was $stripRect vs threshold=${controller.thresholdPx}")
        }
}
