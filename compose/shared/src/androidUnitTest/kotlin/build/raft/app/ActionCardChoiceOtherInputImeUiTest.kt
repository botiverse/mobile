package build.raft.app

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.thread.ActionCardChoiceOtherInput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Task #proj-mobile:#519: Korean 2-set typed into a question card's "Other" answer came out as
 * split jamo ("프롬ㅗ셔ㄴ"). The card's value comes back from the store a frame or more after each
 * edit; the input used to reset its own copy to each late value, which rewrote the text under the
 * open IME composition and ended it. Here the owner is held back on purpose (two edits behind, as a
 * slow store) while a real InputConnection composes syllables, and the text must come out whole.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ActionCardChoiceOtherInputImeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class LaggingOwner {
        var text by mutableStateOf("")
        val inFlight = ArrayDeque<String>()
        var enters = 0

        /** Delivers the oldest edit still on its way while more than [keepBehind] are. */
        fun deliver(keepBehind: Int) {
            while (inFlight.size > keepBehind) text = inFlight.removeFirst()
        }
    }

    private fun ComposeUiTest.showOtherInput(owner: LaggingOwner): View {
        var root: View? = null
        setContent {
            val view = LocalView.current
            SideEffect { root = view }
            RaftDesignSystemTheme {
                ActionCardChoiceOtherInput(
                    text = owner.text,
                    onTextChange = { owner.inFlight.addLast(it) },
                    maxLength = 500,
                    placeholder = "Other",
                    focus = false,
                    onFocusHandled = {},
                    onEnter = { owner.enters++ },
                    modifier = Modifier.testTag(OTHER),
                )
            }
        }
        waitForIdle()
        onNodeWithTag(OTHER).performSemanticsAction(SemanticsActions.RequestFocus)
        waitForIdle()
        onNodeWithTag(OTHER).assertIsFocused()
        return checkNotNull(root)
    }

    private fun ComposeUiTest.ime(root: View, owner: LaggingOwner, step: (InputConnection) -> Unit) {
        runOnIdle {
            val connection = assertNotNull(root.onCreateInputConnection(EditorInfo()))
            step(connection)
        }
        waitForIdle()
        // The store answers, but stays two edits behind the keyboard.
        runOnIdle { owner.deliver(keepBehind = 2) }
        waitForIdle()
    }

    private fun ComposeUiTest.editorText(): String =
        onNodeWithTag(OTHER).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun koreanTwoSetSyllablesComposeWhileTheCardValueLagsBehind() =
        runRobolectricComposeUiTest {
            val owner = LaggingOwner()
            val root = showOtherInput(owner)

            // 프로모 on the 2-set keyboard: ㅍ ㅡ ㄹ ㅗ ㅁ ㅗ. The IME keeps the open syllable marked and,
            // when a vowel takes the last consonant, commits the syllable before it and marks the next.
            ime(root, owner) { it.setComposingText("ㅍ", 1) }
            ime(root, owner) { it.setComposingText("프", 1) }
            ime(root, owner) { it.setComposingText("플", 1) }
            ime(root, owner) {
                it.commitText("프", 1)
                it.setComposingText("로", 1)
            }
            ime(root, owner) { it.setComposingText("롬", 1) }
            ime(root, owner) {
                it.commitText("로", 1)
                it.setComposingText("모", 1)
            }
            assertEquals("프로모", editorText())

            // Done while a syllable is still marked only confirms it (web: Enter with isComposing).
            runOnIdle { assertNotNull(root.onCreateInputConnection(EditorInfo())).performEditorAction(EditorInfo.IME_ACTION_DONE) }
            waitForIdle()
            assertEquals(0, owner.enters)

            ime(root, owner) { it.finishComposingText() }
            runOnIdle { owner.deliver(keepBehind = 0) }
            waitForIdle()
            assertEquals("프로모", editorText())
            assertEquals("프로모", owner.text)

            runOnIdle { assertNotNull(root.onCreateInputConnection(EditorInfo())).performEditorAction(EditorInfo.IME_ACTION_DONE) }
            waitForIdle()
            assertEquals(1, owner.enters)
        }

    @Test
    fun aRealChangeFromTheCardStillReachesTheInput() =
        runRobolectricComposeUiTest {
            val owner = LaggingOwner()
            val root = showOtherInput(owner)
            ime(root, owner) { it.commitText("abc", 1) }
            runOnIdle { owner.deliver(keepBehind = 0) }
            waitForIdle()
            assertEquals("abc", owner.text)

            // The card clears the answer (a submit, or Other taken back and chosen again).
            runOnIdle { owner.text = "" }
            waitForIdle()
            assertEquals("", editorText())
        }

    private companion object {
        const val OTHER = "other_input"
    }
}
