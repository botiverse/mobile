package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import build.raft.app.data.ActionCardFormValue
import build.raft.app.data.ActionCardSpecChoiceField
import build.raft.app.data.ActionCardSpecChoiceOption
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecMsgParam
import build.raft.app.thread.ActionCardChoiceField
import build.raft.app.thread.ActionCardConfirmButton
import build.raft.app.thread.ActionCardInlineQuestionForm
import build.raft.app.thread.QuestionButtons
import build.raft.app.data.ActionCardSpecForm
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #triage:#813 (web slock#18739): a question card's option (at most 40 characters) wraps and shows in
 * full instead of ending in an ellipsis, in the answer sheet's list and on the card's buttons.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActionCardQuestionOptionWrapUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val cjk40 = "这是一个很长的选项标题用来确认在手机宽度下会完整换行显示而不是被截断成一行省略号"
    private val en40 = "Use the staging environment for all runs"

    private fun raw(text: String) = ActionCardSpecMsg("actionCard.text.raw", mapOf("en" to "{t}"), mapOf("t" to ActionCardSpecMsgParam.Text(text)))

    private fun ComposeUiTest.layout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.first()
    }

    /** A width a 40-character label can't fit on one line in (real font metrics: native graphics), however the sides take it. */
    private val narrow = 90.dp

    /** The label's real layout, not its inputs: it ran onto more lines than one, and none was cut off. */
    private fun ComposeUiTest.assertWrapped(text: String, what: String) {
        val result = layout(text)
        assertTrue(result.lineCount > 1, "$what wraps: ${result.lineCount} lines")
        assertFalse(result.didOverflowHeight, "$what is not cut off")
        assertFalse(result.layoutInput.overflow == androidx.compose.ui.text.style.TextOverflow.Ellipsis && result.hasVisualOverflow, "$what has no ellipsis")
    }

    /** The button holding [text] grew past its 32dp one-line height (a fixed height would clip the lines). */
    private fun ComposeUiTest.assertButtonGrew(text: String, what: String) {
        val height = onNodeWithText(text).fetchSemanticsNode().size.height
        assertTrue(height > with(density) { 32.dp.roundToPx() }, "$what grew past one line: $height px")
    }

    private fun choiceField() =
        ActionCardSpecChoiceField(
            name = "q",
            label = raw("Which one?"),
            required = true,
            multiple = false,
            options = listOf(ActionCardSpecChoiceOption("a", raw("Short")), ActionCardSpecChoiceOption("b", raw(cjk40)), ActionCardSpecChoiceOption("c", raw(en40))),
            other = null,
        )

    @Test
    fun choiceListOptionsWrapAtPhoneWidth() = runRobolectricComposeUiTest {
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column(Modifier.width(160.dp)) {
                    ActionCardChoiceField(
                        field = choiceField(),
                        value = ActionCardFormValue.Choice(emptyList()),
                        onValueChange = {},
                        error = null,
                        enabled = true,
                        locale = "en",
                        onEnter = {},
                    )
                }
            }
        }
        assertWrapped(cjk40, "CJK option")
        assertWrapped(en40, "English option")
    }

    @Test
    fun cardButtonsWrapAtPhoneWidth() = runRobolectricComposeUiTest {
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column(Modifier.width(narrow)) {
                    RaftButton(text = en40, onClick = {}, wrapLabel = true)
                    ActionCardConfirmButton(label = cjk40, chosen = false, onClick = {}, enabled = true)
                }
            }
        }
        assertWrapped(en40, "button label")
        assertButtonGrew(en40, "button")
        assertWrapped(cjk40, "confirm button label")
        assertButtonGrew(cjk40, "confirm button")
    }

    @Test
    fun inMessageCardButtonsWrapAtPhoneWidth() = runRobolectricComposeUiTest {
        val field = choiceField().copy(other = null)
        val form = ActionCardSpecForm(title = raw("Q"), submitLabel = raw("Send"), fields = listOf(field))
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column(Modifier.width(narrow)) {
                    QuestionButtons(
                        inline = ActionCardInlineQuestionForm("f", form, listOf(field), "b", raw("Send")),
                        field = field,
                        values = emptyMap(),
                        onValuesChange = {},
                        serverIssues = emptyList(),
                        serverIssuesTraceId = null,
                        canSubmit = true,
                        submitting = false,
                        hint = null,
                        pastDeadlineLine = null,
                        displayLocale = "en",
                        onSend = {},
                    )
                }
            }
        }
        assertWrapped(cjk40, "in-card CJK option")
        assertButtonGrew(cjk40, "in-card CJK option button")
        assertWrapped(en40, "in-card English option")
        assertButtonGrew(en40, "in-card English option button")
    }
}
