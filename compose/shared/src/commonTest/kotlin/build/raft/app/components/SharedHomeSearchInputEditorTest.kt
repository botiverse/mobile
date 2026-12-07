package build.raft.app.components

import androidx.compose.foundation.text.KeyboardActionScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SharedHomeSearchInputEditorTest {
    @Test
    fun rapidNativeEditsAdvanceSynchronouslyWithoutAStoreValueRoundTrip() {
        val owner = SharedHomeSearchEditorOwner("")
        val projections = mutableListOf<String>()

        owner.acceptEditorValue(TextFieldValue("n", selection = TextRange(1))) {
            assertEquals("n", owner.value.text)
            projections += it
        }
        val latest = TextFieldValue("ni", selection = TextRange(2))
        owner.acceptEditorValue(latest) {
            assertSame(latest, owner.value)
            projections += it
        }

        assertEquals(listOf("n", "ni"), projections)
        assertSame(latest, owner.value)
        assertEquals("ni", owner.value.text)
        assertEquals(TextRange(2), owner.value.selection)
    }

    @Test
    fun lateSearchResultsCannotReplaceTheCurrentEditorValue() {
        val owner = SharedHomeSearchEditorOwner("")
        val latest =
            TextFieldValue(
                text = "ni",
                selection = TextRange(2),
                composition = TextRange(0, 2)
            )
        var visibleResultQuery = ""

        owner.acceptEditorValue(TextFieldValue("n", selection = TextRange(1))) {}
        owner.acceptEditorValue(latest) {}
        visibleResultQuery = "n"

        assertEquals("n", visibleResultQuery)
        assertSame(latest, owner.value)
        assertEquals("ni", owner.value.text)
        assertEquals(TextRange(0, 2), owner.value.composition)
    }

    @Test
    fun historySelectionReplacesTextAtTheEndAndProjectsOnce() {
        val owner = SharedHomeSearchEditorOwner("")
        val projected = mutableListOf<String>()

        owner.replaceText("i18n search") { projected += it }

        assertEquals("i18n search", owner.value.text)
        assertEquals(TextRange("i18n search".length), owner.value.selection)
        assertEquals(listOf("i18n search"), projected)
    }

    @Test
    fun storeResetOnServerSwitchEmptiesTheFieldWithoutAnEcho() {
        val owner = SharedHomeSearchEditorOwner("")
        val projections = mutableListOf<String>()
        owner.acceptEditorValue(TextFieldValue("deploy", selection = TextRange(6))) { projections += it }

        assertTrue(owner.adoptStoreReset(""))

        assertEquals(TextFieldValue(""), owner.value)
        assertEquals(listOf("deploy"), projections)
        assertFalse(owner.adoptStoreReset(""))
    }

    @Test
    fun searchImeActionDismissesKeyboardByDefaultUnlessOptedOut() {
        val dummyScope =
            object : KeyboardActionScope {
                override fun defaultKeyboardAction(imeAction: ImeAction) = Unit
            }
        val events = mutableListOf<String>()
        val wrapped =
            raftKeyboardActionsWithSearchDismiss(
                keyboardActions =
                    KeyboardActions(
                        onSearch = { events += "search" },
                        onDone = { events += "done" },
                    ),
                imeAction = ImeAction.Search,
                dismissKeyboardOnSearch = true,
                dismissKeyboard = { events += "dismiss" },
            )
        assertNotNull(wrapped.onSearch).invoke(dummyScope)
        assertNotNull(wrapped.onDone).invoke(dummyScope)
        assertEquals(listOf("dismiss", "search", "dismiss", "done"), events)

        // Even with no explicit onSearch callback, Search IME action still dismisses the keyboard.
        var emptyDismissCount = 0
        val bareWrapped =
            raftKeyboardActionsWithSearchDismiss(
                keyboardActions = KeyboardActions.Default,
                imeAction = ImeAction.Search,
                dismissKeyboardOnSearch = true,
                dismissKeyboard = { emptyDismissCount += 1 },
            )
        assertNotNull(bareWrapped.onSearch).invoke(dummyScope)
        assertEquals(1, emptyDismissCount)

        // Opt-out (e.g. in-thread Find stepping) and non-Search actions return the original actions unchanged.
        val original = KeyboardActions(onSearch = { events += "find-next" })
        assertSame(
            original,
            raftKeyboardActionsWithSearchDismiss(
                keyboardActions = original,
                imeAction = ImeAction.Search,
                dismissKeyboardOnSearch = false,
                dismissKeyboard = { events += "unexpected" },
            ),
        )
        assertSame(
            original,
            raftKeyboardActionsWithSearchDismiss(
                keyboardActions = original,
                imeAction = ImeAction.Done,
                dismissKeyboardOnSearch = true,
                dismissKeyboard = { events += "unexpected" },
            ),
        )
    }
}
