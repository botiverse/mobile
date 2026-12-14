package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftDisplayPreferenceRuntime
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.raftMessageBodyTextStyle
import build.raft.app.thread.shouldSuppressCompactThreadAuthor
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownFitWidth
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Message code blocks with syntax colours (artin task #20 lane K): Kotlin, Python,
 * TypeScript and shell fences, plus a fence with no language that stays plain, in light
 * and dark. Reports land in `build/reports/home-screenshots/`; verify / record as
 * [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
class ThreadCodeHighlightScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    private class MemoryStore : SharedPreferenceStore {
        private val values = mutableMapOf<String, String?>()
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String?) {
            values[key] = value
        }
    }

    // The code block's copy action reaches the clipboard through the live page's bridge.
    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-code-highlight-screenshot"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    @BeforeTest
    fun registerPager() {
        RaftDisplayPreferenceRuntime.resetForTest(MemoryStore())
        PagerManager.register(livePager)
    }

    @AfterTest
    fun unregisterPager() {
        PagerManager.unregister(livePager)
        RaftDisplayPreferenceRuntime.resetForTest(null)
    }

    @Test fun codeBlocksLight() = capture("thread.code-highlight", RaftAppAppearance.Light)

    @Test fun codeBlocksDark() = capture("thread.code-highlight.dark", RaftAppAppearance.Dark)

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h560dp-xxhdpi")
    fun codeBlockScrollFirstLineClearanceLight() =
        captureCustom("thread.code-block-scroll-clearance", RaftAppAppearance.Light) {
            CodeBlockScrollClearanceRows()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h700dp-xxhdpi")
    fun codeBlockWrappedAndShareImageClearanceLight() {
        RaftDisplayPreferenceRuntime.setCodeBlockWrap(true)
        captureCustom("thread.code-block-wrapped-clearance", RaftAppAppearance.Light) {
            CodeBlockWrappedClearanceRows()
        }
    }

    private fun capture(name: String, appearance: RaftAppAppearance) =
        captureCustom(name, appearance) { CodeBlockRows() }

    private fun captureCustom(
        name: String,
        appearance: RaftAppAppearance,
        content: @Composable () -> Unit,
    ) =
        RaftRobolectricScreenshot.capture(
            name,
            appearance,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(livePager)) {
                RaftDesignSystemTheme { content() }
            }
        }
}

private val fence = "```"

private val kotlinAndPython =
    """
    Kotlin and Python:
    ${fence}kotlin
    @Composable
    fun Greeting(name: String) {
        val count = 42 // shown once
        Text("Hello, ${'$'}name")
    }
    $fence
    ${fence}py
    def area(r: float) -> float:
        # pi times r squared
        return 3.14 * r ** 2
    $fence
    """.trimIndent()

private val typescriptShellPlain =
    """
    TypeScript, shell and plain:
    ${fence}ts
    const url = "https://raft.build/docs";
    export async function load(id: number) {
      return await fetch(`${'$'}{url}/${'$'}{id}`);
    }
    $fence
    ${fence}bash
    if [ -z "${'$'}TOKEN" ]; then echo "missing"; fi
    $fence
    $fence
    plain text keeps one colour: if return 42
    $fence
    """.trimIndent()

@Composable
private fun CodeBlockRows() {
    val rows =
        listOf(
            RaftThreadMessageItem(
                id = "kotlin-python",
                authorId = "user-artin",
                authorName = "artin",
                authorKind = "human",
                avatarLabel = "A",
                timestampLabel = "2026-10-24T09:40:00Z",
                body = kotlinAndPython,
            ),
            RaftThreadMessageItem(
                id = "ts-shell-plain",
                authorId = "user-artin",
                authorName = "artin",
                authorKind = "human",
                avatarLabel = "A",
                timestampLabel = "2026-10-24T09:41:00Z",
                body = typescriptShellPlain,
            ),
        )
    Column(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
        rows.forEachIndexed { index, message ->
            val suppress = shouldSuppressCompactThreadAuthor(rows.getOrNull(index - 1), message, localOffsetMinutes = 0)
            ThreadMessageCard(
                message = message,
                messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                compactConsecutiveMessages = true,
                suppressRepeatedAuthor = suppress,
                timestampLabel = "9:${message.timestampLabel.substring(14, 16)} AM",
                onShowActions = {},
                onOpenMember = {},
                onOpenThread = {},
                onOpenTask = {},
                onOpenTaskStatusMenu = {},
                onToggleReaction = {},
                onOpenAttachment = {},
                onOpenMarkdownTag = { _, _ -> },
                onOpenMarkdownUrl = {},
                isMarkdownTagValid = { false },
            )
        }
    }
}

private val scrollClearanceFixture =
    """
    First line fits before Copy (27 chars) vs enters Copy plate (30 chars):
    ${fence}py
    def area(r: float) -> Bool:
        return 3.14 * r ** 2
    $fence
    ${fence}py
    def area_v(r: float) -> float:
        return 3.14 * r ** 2
    $fence
    ${fence}ts
    const url = "https://raft.build/docs/code-block-horizontal-scroll";
    $fence
    """.trimIndent()

private val wrappedFirstLineFixture =
    """
    Wrapped mode (long first line clears Wrap + Copy):
    ${fence}ts
    const wrappedFirstLine = "alpha beta gamma delta epsilon zeta eta theta";
    return wrappedFirstLine.trim();
    $fence
    """.trimIndent()

private val shareImageFirstLineFixture =
    """
    Share image fitWidth (long first line clears Copy):
    ${fence}ts
    const shareFirstLine = "alpha beta gamma delta epsilon zeta eta theta";
    return shareFirstLine.trim();
    $fence
    """.trimIndent()

@Composable
private fun CodeBlockScrollClearanceRows() {
    val message =
        RaftThreadMessageItem(
            id = "code-scroll-clearance",
            authorId = "user-artin",
            authorName = "artin",
            authorKind = "human",
            avatarLabel = "A",
            timestampLabel = "2026-10-24T09:42:00Z",
            body = scrollClearanceFixture,
        )
    Column(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
        ThreadMessageCard(
            message = message,
            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
            compactConsecutiveMessages = true,
            suppressRepeatedAuthor = false,
            timestampLabel = "9:42 AM",
            onShowActions = {},
            onOpenMember = {},
            onOpenThread = {},
            onOpenTask = {},
            onOpenTaskStatusMenu = {},
            onToggleReaction = {},
            onOpenAttachment = {},
            onOpenMarkdownTag = { _, _ -> },
            onOpenMarkdownUrl = {},
            isMarkdownTagValid = { false },
        )
    }
}

@Composable
private fun CodeBlockWrappedClearanceRows() {
    val wrappedMessage =
        RaftThreadMessageItem(
            id = "code-wrapped-clearance",
            authorId = "user-artin",
            authorName = "artin",
            authorKind = "human",
            avatarLabel = "A",
            timestampLabel = "2026-10-24T09:43:00Z",
            body = wrappedFirstLineFixture,
        )
    val shareMessage =
        RaftThreadMessageItem(
            id = "code-share-clearance",
            authorId = "user-artin",
            authorName = "artin",
            authorKind = "human",
            avatarLabel = "A",
            timestampLabel = "2026-10-24T09:44:00Z",
            body = shareImageFirstLineFixture,
        )
    Column(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
        ThreadMessageCard(
            message = wrappedMessage,
            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
            compactConsecutiveMessages = true,
            suppressRepeatedAuthor = false,
            timestampLabel = "9:43 AM",
            onShowActions = {},
            onOpenMember = {},
            onOpenThread = {},
            onOpenTask = {},
            onOpenTaskStatusMenu = {},
            onToggleReaction = {},
            onOpenAttachment = {},
            onOpenMarkdownTag = { _, _ -> },
            onOpenMarkdownUrl = {},
            isMarkdownTagValid = { false },
        )
        CompositionLocalProvider(LocalRaftMarkdownFitWidth provides true) {
            ThreadMessageCard(
                message = shareMessage,
                messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                compactConsecutiveMessages = true,
                suppressRepeatedAuthor = true,
                timestampLabel = "9:44 AM",
                onShowActions = {},
                onOpenMember = {},
                onOpenThread = {},
                onOpenTask = {},
                onOpenTaskStatusMenu = {},
                onToggleReaction = {},
                onOpenAttachment = {},
                onOpenMarkdownTag = { _, _ -> },
                onOpenMarkdownUrl = {},
                isMarkdownTagValid = { false },
            )
        }
    }
}
