package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftCombobox
import build.raft.designsystem.components.RaftComboboxMenuRows
import build.raft.designsystem.components.RaftComboboxOption
import build.raft.designsystem.components.RaftComboboxSheetSurface
import build.raft.designsystem.components.RaftComboboxSheetThreshold
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftMenuSurface
import build.raft.designsystem.components.RaftMultiCombobox
import build.raft.designsystem.components.RaftSheetScrimTestTag
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Semantics, search and picking of [RaftCombobox] / [RaftMultiCombobox] (compose ui-test, desktop).
 * The test window is 1024dp wide, so the cases pin the window's scale: a phone's
 * ([RaftScale.Compact], the sheet) unless they are about a wide window.
 */
@OptIn(ExperimentalTestApi::class)
class RaftComboboxSemanticsTest {
    private fun themed(scale: RaftScale = RaftScale.Compact, content: @Composable () -> Unit): @Composable () -> Unit = {
        RaftTheme(appearance = RaftAppearance.Light, systemDark = false, scale = scale, content = content)
    }

    /** A few values: the anchored list. */
    private val models =
        listOf(
            RaftComboboxOption("opus", "Claude Opus", group = "Anthropic"),
            RaftComboboxOption("sonnet", "Claude Sonnet", group = "Anthropic"),
            RaftComboboxOption("codex", "GPT-5 Codex", group = "OpenAI", keywords = listOf("openai")),
        )

    /** More than [RaftComboboxSheetThreshold]: the sheet. */
    private val manyModels = models + (1..RaftComboboxSheetThreshold).map { RaftComboboxOption("m$it", "Model $it", group = "Other") }

    private val noModels: (String) -> String = { "No models match \"$it\"" }

    /** An option row in the open list: the selectable node with this label (not the trigger). */
    private fun option(label: String) = hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)

    private val selectableRow = SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)

    @Test
    fun aFewValuesOpenTheAnchoredListWithoutSearchAndAPickClosesIt() =
        runComposeUiTest {
            var value by mutableStateOf<String?>("opus")
            setContent(
                themed {
                    RaftField(label = "Model") {
                        RaftCombobox(value, models, { value = it }, emptyText = noModels, placeholder = "Choose a model")
                    }
                },
            )
            val trigger = onNodeWithContentDescription("Model, Claude Opus")
            trigger.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList))
            trigger.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
            trigger.performClick()
            waitForIdle()
            onNodeWithContentDescription("Model, Claude Opus").assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))
            // A Select's list: no search row, so no keyboard.
            onAllNodes(hasSetTextAction()).assertCountEquals(0)
            // Each option is one selectable node with its state; group labels are headings.
            onAllNodes(selectableRow).assertCountEquals(models.size)
            onNode(option("Claude Opus")).assertIsSelected()
            onNode(option("Claude Sonnet")).assertIsNotSelected()
            onNodeWithText("Anthropic").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            onNode(option("GPT-5 Codex")).performClick()
            waitForIdle()
            assertEquals("codex", value)
            onAllNodes(selectableRow).assertCountEquals(0)
            onNodeWithContentDescription("Model, GPT-5 Codex").assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
        }

    @Test
    fun manyValuesOpenTheSheetWithAnUnfocusedSearchThatFilters() =
        runComposeUiTest {
            var value by mutableStateOf<String?>(null)
            setContent(
                themed {
                    RaftCombobox(value, manyModels, { value = it }, emptyText = noModels, placeholder = "Choose a model", label = "Model")
                },
            )
            onNodeWithContentDescription("Model, Choose a model").performClick()
            waitForIdle()
            // A phone: the bottom sheet over its scrim.
            onNodeWithTag(RaftSheetScrimTestTag).assertExists()
            // A pure pick: the search row waits for a tap; no keyboard on open.
            onNode(hasSetTextAction()).assertIsNotFocused()
            onNode(hasSetTextAction()).performTextInput("openai")
            waitForIdle()
            onAllNodes(selectableRow).assertCountEquals(1)
            // The other groups' labels go with their options.
            onNodeWithText("Anthropic").assertDoesNotExist()
            onNode(hasSetTextAction()).performTextInput("zz")
            waitForIdle()
            onAllNodes(selectableRow).assertCountEquals(0)
            onNodeWithText("No models match \"openaizz\"")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        }

    /**
     * #306: a wide window (a tablet, the web's layout) opens the search in place, raft-ui's
     * Combobox popup under the field, as the web does: no sheet over a scrim. Its search row
     * (not focused for a pure pick) filters, and a pick closes it.
     */
    @Test
    fun onAWideWindowManyValuesOpenTheSearchUnderTheFieldNotASheet() =
        runComposeUiTest {
            var value by mutableStateOf<String?>(null)
            setContent(
                themed(RaftScale.Wide) {
                    RaftCombobox(value, manyModels, { value = it }, emptyText = noModels, placeholder = "Choose a model", label = "Model")
                },
            )
            onNodeWithContentDescription("Model, Choose a model").performClick()
            waitForIdle()
            onNodeWithTag(RaftSheetScrimTestTag).assertDoesNotExist()
            onNode(hasSetTextAction()).assertIsNotFocused()
            onNode(hasSetTextAction()).performTextInput("openai")
            waitForIdle()
            onAllNodes(selectableRow).assertCountEquals(1)
            onNode(option("GPT-5 Codex")).performClick()
            waitForIdle()
            assertEquals("codex", value)
            onAllNodes(hasSetTextAction()).assertCountEquals(0)
            onNodeWithContentDescription("Model, GPT-5 Codex").assertExists()
        }

    /**
     * #306 review: the wide popup lists its rows lazily (models and people can be hundreds), and
     * the keyboard still reaches every one of them: opened from the keyboard its first row has
     * focus, End takes the last row, out of view below, scrolled to and focused, and Enter picks it.
     */
    @Test
    fun onAWideWindowTheKeyboardReachesEveryRowOfTheLazyList() =
        runComposeUiTest {
            var value by mutableStateOf<String?>(null)
            setContent(
                themed(RaftScale.Wide) {
                    val inputModes = LocalInputModeManager.current
                    SideEffect { inputModes.requestInputMode(InputMode.Keyboard) }
                    RaftCombobox(value, manyModels, { value = it }, emptyText = noModels, placeholder = "Choose a model", label = "Model")
                },
            )
            val trigger = onNodeWithContentDescription("Model, Choose a model")
            trigger.requestFocus()
            trigger.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            onNode(option("Claude Opus")).assertIsFocused()
            onNode(option("Claude Opus")).performKeyInput { pressKey(Key.MoveEnd) }
            waitForIdle()
            onNode(option("Model $RaftComboboxSheetThreshold")).assertIsFocused()
            onNode(option("Model $RaftComboboxSheetThreshold")).performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertEquals("m$RaftComboboxSheetThreshold", value)
        }

    @Test
    fun aMultipleComboboxKeepsTheSheetOpenUntilDoneAndChipsRemove() =
        runComposeUiTest {
            var values by mutableStateOf(listOf("opus"))
            setContent(
                themed {
                    RaftField(label = "Models") {
                        RaftMultiCombobox(values, models, { values = it }, emptyText = noModels, placeholder = "Add models")
                    }
                },
            )
            onNodeWithContentDescription("Remove Claude Opus").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            onNodeWithContentDescription("Models, Claude Opus").performClick()
            waitForIdle()
            // Several values: always the sheet, its search not focused (no create).
            onNode(hasSetTextAction()).assertIsNotFocused()
            onNode(option("Claude Sonnet")).performClick()
            waitForIdle()
            assertEquals(listOf("opus", "sonnet"), values)
            // Still open; both are chosen. Picking a chosen one removes it.
            onNode(option("Claude Sonnet")).assertIsSelected()
            onNode(option("Claude Opus")).performClick()
            waitForIdle()
            assertEquals(listOf("sonnet"), values)
            onNodeWithText("Done").performClick()
            waitForIdle()
            onAllNodes(selectableRow).assertCountEquals(0)
            onNodeWithContentDescription("Remove Claude Sonnet").performClick()
            waitForIdle()
            assertEquals(emptyList<String>(), values)
            onNodeWithContentDescription("Models, Add models").assertExists()
        }

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            action(layouts)
        }
        return layouts.first()
    }

    private fun assertWrappedInFull(layout: TextLayoutResult, expectedText: String, context: String) {
        assertFalse(layout.didOverflowHeight, "$context must not overflow vertically")
        assertFalse((0 until layout.lineCount).any { layout.isLineEllipsized(it) }, "$context must not ellipsize any line")
        assertEquals(expectedText.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true), "$context must render all characters")
        assertTrue(layout.lineCount > 2, "$context expected >2 lines, got ${layout.lineCount}")
    }

    private fun assertClampedAtTwoLines(layout: TextLayoutResult, context: String) {
        assertEquals(2, layout.lineCount, "$context must clamp to 2 lines")
        assertTrue(layout.isLineEllipsized(1), "$context second line must be ellipsized")
    }

    @Test
    fun wrapLabelAndCreateRowWrapInFullInSheetAnchoredListAndWidePopover() =
        runComposeUiTest {
            val longSavedId = "accounts/fireworks/routers/deepseek-v4p1-flash-1214-us-spot-long-custom-model-identifier"
            val longUnbrokenId = "customunbrokenmodelidentifier0123456789abcdefghijklmnopqrstuvwxyz0123456789abcdef"
            val longClampedId = "accounts/fireworks/routers/deepseek-v4p1-flash-1214-us-spot-long-listed-model-identifier"
            val longTypedId = "accounts/fireworks/routers/qwen3-coder-480b-a35b-instruct-us-spot-long-typed-model-id"
            val options =
                listOf(
                    RaftComboboxOption(longSavedId, longSavedId, description = "Custom", wrapLabel = true, testTag = "saved-wrapped"),
                    RaftComboboxOption(longClampedId, longClampedId, testTag = "listed-clamped"),
                    RaftComboboxOption(longUnbrokenId, longUnbrokenId, badge = "Experimental", wrapLabel = true, testTag = "unbroken-badge-wrapped"),
                )
            var mode by mutableStateOf(0)
            var created by mutableStateOf<String?>(null)
            setContent {
                when (mode) {
                    0 ->
                        // Narrow phone sheet: wrapLabel = true (slash/hyphen + unbroken token with badge) wraps in full, default clamps to 2 lines.
                        themed(RaftScale.Compact) {
                            Box(Modifier.width(240.dp)) {
                                RaftComboboxSheetSurface(
                                    title = "Model",
                                    query = "",
                                    onQueryChange = {},
                                    options = options,
                                    isSelected = { it == longSavedId },
                                    onPick = {},
                                    emptyText = noModels,
                                    onCreate = { created = it },
                                    modifier = Modifier.height(480.dp),
                                )
                            }
                        }()
                    1 ->
                        // Narrow phone sheet with long typed custom value in "Use “…”" create row.
                        themed(RaftScale.Compact) {
                            Box(Modifier.width(240.dp)) {
                                RaftComboboxSheetSurface(
                                    title = "Model",
                                    query = longTypedId,
                                    onQueryChange = {},
                                    options = models,
                                    isSelected = { false },
                                    onPick = {},
                                    emptyText = noModels,
                                    onCreate = { created = it },
                                    modifier = Modifier.height(480.dp),
                                )
                            }
                        }()
                    2 ->
                        // Anchored dropdown menu list (<= 10 options): wrapLabel = true wraps in full, default clamps to 2 lines.
                        themed(RaftScale.Compact) {
                            RaftMenuSurface(width = 220.dp) {
                                RaftComboboxMenuRows(
                                    options = options,
                                    isSelected = { it == longSavedId },
                                    onPick = {},
                                    emptyText = noModels,
                                )
                            }
                        }()
                    else ->
                        // Wide popover (220dp trigger width): both wrapLabel = true and "Use “…”" create row wrap in full.
                        themed(RaftScale.Wide) {
                            Box(Modifier.width(220.dp)) {
                                RaftCombobox(
                                    value = longSavedId,
                                    options = options,
                                    onValueChange = {},
                                    emptyText = noModels,
                                    create = { created = it },
                                    label = "Model",
                                )
                            }
                        }()
                }
            }
            waitForIdle()

            // 0: Phone sheet options (slash/hyphen, unbroken alphanumeric + badge, and default 2-line clamp)
            assertWrappedInFull(onNodeWithTag("saved-wrapped").textLayout(), longSavedId, "sheet saved wrapLabel")
            assertWrappedInFull(onNodeWithTag("unbroken-badge-wrapped").textLayout(), longUnbrokenId, "sheet unbroken+badge wrapLabel")
            assertClampedAtTwoLines(onNodeWithTag("listed-clamped").textLayout(), "sheet default option")

            // 1: Phone sheet "Use “…”" create row
            mode = 1
            waitForIdle()
            val expectedCreateText = "Use “$longTypedId”"
            val sheetCreateNode = onNode(option(expectedCreateText))
            assertWrappedInFull(sheetCreateNode.textLayout(), expectedCreateText, "sheet create row")
            sheetCreateNode.performClick()
            waitForIdle()
            assertEquals(longTypedId, created)

            // 2: Anchored dropdown list
            mode = 2
            waitForIdle()
            assertWrappedInFull(onNodeWithTag("saved-wrapped").textLayout(), longSavedId, "anchored menu wrapLabel")
            assertWrappedInFull(onNodeWithTag("unbroken-badge-wrapped").textLayout(), longUnbrokenId, "anchored menu unbroken+badge wrapLabel")
            assertClampedAtTwoLines(onNodeWithTag("listed-clamped").textLayout(), "anchored menu default option")

            // 3: Wide popover
            created = null
            mode = 3
            waitForIdle()
            onNodeWithContentDescription("Model, $longSavedId").performClick()
            waitForIdle()
            assertWrappedInFull(onNodeWithTag("saved-wrapped").textLayout(), longSavedId, "popover wrapLabel")
            assertWrappedInFull(onNodeWithTag("unbroken-badge-wrapped").textLayout(), longUnbrokenId, "popover unbroken+badge wrapLabel")
            assertClampedAtTwoLines(onNodeWithTag("listed-clamped").textLayout(), "popover default option")

            onNode(hasSetTextAction()).performTextInput(longTypedId)
            waitForIdle()
            val popoverCreateNode = onNode(option(expectedCreateText))
            assertWrappedInFull(popoverCreateNode.textLayout(), expectedCreateText, "popover create row")
            popoverCreateNode.performClick()
            waitForIdle()
            assertEquals(longTypedId, created)
        }
}
