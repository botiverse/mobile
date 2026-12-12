package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.raftMessageBodyTextStyle
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #proj-mobile:#628: symbols Space Grotesk / Space Mono lack (Archer's "↻", arrows, math and
 * keyboard symbols) in a message body, a markdown list and inline code. They draw from the
 * bundled symbol face (res/font/raft_symbols_fallback.ttf), not as the brand face's boxed "?".
 * RaftSymbolFallbackGlyphTest proves the glyph source pixel by pixel; this golden shows the
 * message as a reader sees it. Reports land in `build/reports/home-screenshots/`; verify / record
 * as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageSymbolFallbackScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h420dp-xxhdpi")
    fun phone() =
        RaftRobolectricScreenshot.capture(
            "thread.message-symbol-fallback.phone",
            RaftAppAppearance.Light,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme { SymbolMessages() }
            }
        }
}

private val symbolMessages =
    listOf(
        "a ↻ beside the runtime field in the create-agent and edit-runtime forms.",
        "- arrows: → ⇄ ↻ ⟳ ⇧ ⏎\n- math: ≥ ∑ ⊕ ∯ ≇\n- marks: ✓ ⌘ ⌥ ★ ␣\n\n`⌘ ↻ ⇄ ✓` in code",
    ).mapIndexed { index, body ->
        RaftThreadMessageItem(
            id = "msg-symbols-$index",
            authorId = "agent-archer",
            authorName = "Archer",
            authorKind = "agent",
            avatarLabel = "A",
            timestampLabel = "2026-12-12T04:3$index:00Z",
            body = body,
        )
    }

@Composable
private fun SymbolMessages() {
    Column(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
        symbolMessages.forEach { message ->
            ThreadMessageCard(
                message = message,
                messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                timestampLabel = message.timestampLabel.substring(11, 16),
                onShowActions = {},
                onOpenMember = {},
                onOpenThread = {},
                onOpenTask = {},
                onOpenTaskStatusMenu = {},
                onToggleReaction = {},
                onOpenAttachment = {},
                onOpenMarkdownTag = { _, _ -> },
                onOpenMarkdownUrl = {},
            )
        }
    }
}
