package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.raftLongValueTitle
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * A value too long for a one-line field (raft-ui 0.120.11, Forms > Long values in fields): cut off
 * with an ellipsis and its whole text in a tooltip until people type in it, and never a tooltip
 * with a password in it.
 */
@OptIn(ExperimentalTestApi::class)
class RaftTextFieldLongValueTest {
    private val long = "accounts/fireworks/routers/deepseek-v4p1-flash-1214-us-spot-long"
    private lateinit var focus: FocusManager

    private fun ComposeUiTest.show(content: @Composable () -> Unit) =
        setContent {
            RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                focus = LocalFocusManager.current
                Column(Modifier.padding(80.dp).width(300.dp)) { content() }
            }
        }

    /** The tooltip's text; the field's own value is `EditableText`, not `Text`. */
    private fun tooltip(text: String) =
        SemanticsMatcher("shows \"$text\"") { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == text }
        }

    private fun ComposeUiTest.hover(tag: String) {
        onNodeWithTag(tag).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(500)
        waitForIdle()
    }

    private fun ComposeUiTest.leave(tag: String) {
        onNodeWithTag(tag).performMouseInput { moveTo(bottomRight + Offset(60f, 60f)) }
        mainClock.advanceTimeBy(500)
        waitForIdle()
    }

    private fun ImageBitmap.pixels(): IntArray = toPixelMap().buffer

    @Test
    fun aMouseOverACutOffValueShowsAllOfItUntilTheFieldIsFocused() =
        runComposeUiTest {
            show { RaftTextField(long, {}, Modifier.testTag("field")) }
            hover("field")
            onNode(tooltip(long)).assertExists()
            leave("field")
            onNode(tooltip(long)).assertDoesNotExist()

            onNodeWithTag("field").requestFocus()
            waitForIdle()
            hover("field")
            onNode(tooltip(long)).assertDoesNotExist()
        }

    @Test
    fun aReadOnlyValueKeepsItsTooltipWhileFocused() =
        runComposeUiTest {
            show { RaftTextField(long, {}, Modifier.testTag("field"), readOnly = true) }
            onNodeWithTag("field").requestFocus()
            waitForIdle()
            hover("field")
            onNode(tooltip(long)).assertExists()
        }

    @Test
    fun aValueThatFitsAndASecretHaveNoTooltip() =
        runComposeUiTest {
            show {
                RaftTextField("wug", {}, Modifier.testTag("short"))
                RaftTextField(long, {}, Modifier.testTag("masked"), visualTransformation = PasswordVisualTransformation())
                // A secret people chose to show is still a secret.
                RaftTextField(
                    long,
                    {},
                    Modifier.testTag("shown"),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
            for ((tag, text) in listOf("short" to "wug", "masked" to long, "masked" to "•".repeat(long.length), "shown" to long)) {
                hover(tag)
                onNode(tooltip(text)).assertDoesNotExist()
                leave(tag)
            }
        }

    @Test
    fun aFieldLeftAtItsEndGoesBackToTheStartOfItsValue() =
        runComposeUiTest {
            show { Box(Modifier.testTag("box")) { RaftTextField(long, {}, Modifier.testTag("field")) } }
            waitForIdle()
            val before = onNodeWithTag("box").captureToImage().pixels()

            onNodeWithTag("field").requestFocus()
            onNodeWithTag("field").performTextInputSelection(TextRange(long.length))
            waitForIdle()
            assertFalse(before.contentEquals(onNodeWithTag("box").captureToImage().pixels()))

            runOnIdle { focus.clearFocus() }
            waitForIdle()
            assertContentEquals(before, onNodeWithTag("box").captureToImage().pixels())
        }

    /** A state the caller holds starts with its caret at the end, and the editor scrolls to it. */
    @Test
    fun aValueWithItsCaretAtTheEndRestsAtItsStart() =
        runComposeUiTest {
            show {
                Box(Modifier.testTag("start")) { RaftTextField(remember { TextFieldState(long, TextRange.Zero) }) }
                Box(Modifier.testTag("end")) { RaftTextField(remember { TextFieldState(long) }) }
            }
            waitForIdle()
            assertContentEquals(
                onNodeWithTag("start").captureToImage().pixels(),
                onNodeWithTag("end").captureToImage().pixels(),
            )
        }

    @Test
    fun theTooltipOfAVeryLongValueIsCapped() {
        assertNull(raftLongValueTitle("   "))
        assertEquals(long, raftLongValueTitle(long))
        assertEquals("a".repeat(500) + "…", raftLongValueTitle("a".repeat(5_000)))
    }
}
