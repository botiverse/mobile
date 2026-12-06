package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftChoiceList
import build.raft.designsystem.components.RaftChoiceListItem
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftFitToolbar
import build.raft.designsystem.components.RaftFitToolbarOption
import build.raft.designsystem.components.RaftFitToolbarScope
import build.raft.designsystem.components.RaftFitToolbarSearch
import build.raft.designsystem.components.RaftMenuSearchField
import build.raft.designsystem.components.RaftMultiChoiceList
import build.raft.designsystem.components.RaftSheet
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Typing ends on its own (dm:@Reef:#2): the Search key of a DS search field hides the keyboard and
 * clears focus unless the caller handles it; choosing a row or dragging a choice list does too; a
 * tap on the blank part of a dialog's or sheet's card clears focus, while a tap the card's
 * children take stays theirs.
 */
@OptIn(ExperimentalTestApi::class)
class RaftKeyboardDismissUiTest {
    private class FakeKeyboard : SoftwareKeyboardController {
        var hides = 0

        override fun show() {}

        override fun hide() {
            hides++
        }
    }

    private fun options(count: Int) = (1..count).map { RaftChoiceListItem("o$it", "Option $it") }

    private fun ComposeUiTest.show(keyboard: FakeKeyboard, content: @Composable () -> Unit) =
        setContent {
            RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard, content = content)
            }
        }

    @Composable
    private fun ChoiceList(value: String?, onValueChange: (String) -> Unit, onSearch: (() -> Unit)? = null) =
        RaftChoiceList(
            items = options(8),
            value = value,
            onValueChange = onValueChange,
            searchPlaceholder = "Search",
            clearSearchLabel = "Clear",
            noMatchLabel = "No matches",
            emptyLabel = "Nothing",
            onSearch = onSearch,
        )

    @Test
    fun theChoiceListSearchKeyHidesTheKeyboardAndClearsFocus() =
        runComposeUiTest {
            val keyboard = FakeKeyboard()
            show(keyboard) { ChoiceList(value = null, onValueChange = {}) }
            val field = onNode(hasSetTextAction())
            field.requestFocus()
            field.assertIsFocused()
            field.performImeAction()
            waitForIdle()
            field.assertIsNotFocused()
            assertEquals(1, keyboard.hides)
        }

    @Test
    fun aCallersOnSearchReplacesTheDefault() =
        runComposeUiTest {
            val keyboard = FakeKeyboard()
            var searched = 0
            show(keyboard) { ChoiceList(value = null, onValueChange = {}, onSearch = { searched++ }) }
            val field = onNode(hasSetTextAction())
            field.requestFocus()
            field.performImeAction()
            waitForIdle()
            assertEquals(1, searched)
            field.assertIsFocused()
            assertEquals(0, keyboard.hides)
        }

    @Test
    fun choosingARowHidesTheKeyboardAndClearsFocus() =
        runComposeUiTest {
            val keyboard = FakeKeyboard()
            var value by mutableStateOf<String?>(null)
            show(keyboard) { ChoiceList(value = value, onValueChange = { value = it }) }
            val field = onNode(hasSetTextAction())
            field.requestFocus()
            field.assertIsFocused()
            onNodeWithText("Option 2").performClick()
            waitForIdle()
            assertEquals("o2", value)
            field.assertIsNotFocused()
            assertTrue(keyboard.hides >= 1)
        }

    @Test
    fun tickingAMultiChoiceRowOrDraggingTheRowsHidesTheKeyboard() =
        runComposeUiTest {
            val keyboard = FakeKeyboard()
            var values by mutableStateOf(setOf<String>())
            var query by mutableStateOf("")
            show(keyboard) {
                RaftMultiChoiceList(
                    items = options(30),
                    values = values,
                    onValuesChange = { values = it },
                    query = query,
                    onQueryChange = { query = it },
                    searchPlaceholder = "Search",
                    clearSearchLabel = "Clear",
                    noMatchLabel = "No matches",
                    emptyLabel = "Nothing",
                )
            }
            val field = onNode(hasSetTextAction())
            field.requestFocus()
            onNodeWithText("Option 1").performClick()
            waitForIdle()
            assertEquals(setOf("o1"), values)
            field.assertIsNotFocused()
            val afterTick = keyboard.hides
            assertTrue(afterTick >= 1)

            field.requestFocus()
            field.assertIsFocused()
            onNodeWithText("Option 3").performTouchInput { swipeUp() }
            waitForIdle()
            field.assertIsNotFocused()
            assertTrue(keyboard.hides > afterTick, "a drag of the rows hides the keyboard")
            assertEquals(setOf("o1"), values, "a drag chooses nothing")
        }

    @Test
    fun theFitToolbarSearchKeyHidesTheKeyboardAndClearsFocus() =
        runComposeUiTest {
            val keyboard = FakeKeyboard()
            var query by mutableStateOf("")
            show(keyboard) {
                Box(Modifier.width(1024.dp)) {
                    RaftFitToolbar(
                        scope =
                            RaftFitToolbarScope(
                                options = listOf(RaftFitToolbarOption("all", "All", 17)),
                                selectedKey = "all",
                                onSelect = {},
                                label = "Show",
                            ),
                        search =
                            RaftFitToolbarSearch(
                                value = query,
                                onValueChange = { query = it },
                                label = "Search members",
                                testTag = "toolbar-search",
                            ),
                    )
                }
            }
            val field = onNodeWithTag("toolbar-search", useUnmergedTree = true)
            field.requestFocus()
            field.assertIsFocused()
            field.performImeAction()
            waitForIdle()
            field.assertIsNotFocused()
            assertEquals(1, keyboard.hides)
        }

    @Test
    fun theMenuSearchRowHasASearchKeyThatHidesTheKeyboard() =
        runComposeUiTest {
            val keyboard = FakeKeyboard()
            var query by mutableStateOf("")
            show(keyboard) { RaftMenuSearchField(value = query, onValueChange = { query = it }, placeholder = "Filter") }
            val field = onNode(hasSetTextAction())
            field.requestFocus()
            field.assertIsFocused()
            field.performImeAction()
            waitForIdle()
            field.assertIsNotFocused()
            assertEquals(1, keyboard.hides)
        }

    @Test
    fun aTapOnADialogsBlankCardClearsFocusButNotATapOnItsChildren() =
        runComposeUiTest {
            var draft by mutableStateOf("")
            var clicks = 0
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                    RaftDialog(onDismissRequest = {}, title = "Rename") {
                        Column {
                            RaftText("Pick a short name.")
                            RaftTextField(value = draft, onValueChange = { draft = it }, modifier = Modifier.testTag("dialog-field"))
                            RaftButton(text = "Check", onClick = { clicks++ })
                        }
                    }
                }
            }
            val field = onNodeWithTag("dialog-field")
            field.requestFocus()
            field.assertIsFocused()

            // The field's own tap keeps focus; a button keeps its click.
            field.performClick()
            waitForIdle()
            field.assertIsFocused()
            onNodeWithText("Check").performClick()
            waitForIdle()
            assertEquals(1, clicks)

            field.requestFocus()
            field.assertIsFocused()
            onNodeWithText("Pick a short name.").performClick()
            waitForIdle()
            field.assertIsNotFocused()
        }

    @Test
    fun aTapOnASheetsBlankCardClearsFocus() =
        runComposeUiTest {
            var draft by mutableStateOf("")
            var dismissed = 0
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                    RaftSheet(onDismissRequest = { dismissed++ }, title = "Filter") {
                        RaftText("Type a name to filter.")
                        RaftTextField(value = draft, onValueChange = { draft = it }, modifier = Modifier.testTag("sheet-field"))
                    }
                }
            }
            val field = onNodeWithTag("sheet-field")
            field.requestFocus()
            field.assertIsFocused()
            onNodeWithText("Type a name to filter.").performClick()
            waitForIdle()
            field.assertIsNotFocused()
            assertEquals(0, dismissed, "a tap on the card never reaches the scrim")
        }
}
