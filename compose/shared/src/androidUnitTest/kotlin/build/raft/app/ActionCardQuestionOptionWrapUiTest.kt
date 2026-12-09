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

/**
 * #triage:#813 (web slock#18739): a question card's option (at most 40 characters) wraps and shows in
 * full instead of ending in an ellipsis, in the answer sheet's list and on the card's buttons.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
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

    /** Robolectric's stand-in font measures every glyph ~1px, so the text's own wrap settings are what is asserted. */
    private fun ComposeUiTest.wraps(text: String): Boolean = layout(text).layoutInput.let { it.maxLines == Int.MAX_VALUE && it.softWrap }

    @Test
    fun choiceListOptionsWrapAtPhoneWidth() = runRobolectricComposeUiTest {
        val field =
            ActionCardSpecChoiceField(
                name = "q",
                label = raw("Which one?"),
                required = true,
                multiple = false,
                options = listOf(ActionCardSpecChoiceOption("a", raw("Short")), ActionCardSpecChoiceOption("b", raw(cjk40)), ActionCardSpecChoiceOption("c", raw(en40))),
                other = null,
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column(Modifier.width(160.dp)) {
                    ActionCardChoiceField(
                        field = field,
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
        assertTrue(wraps(cjk40), "CJK option wraps")
        assertTrue(wraps(en40), "English option wraps")
    }

    @Test
    fun cardButtonsWrapAtPhoneWidth() = runRobolectricComposeUiTest {
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column(Modifier.width(140.dp)) {
                    RaftButton(text = "Short", onClick = {})
                    RaftButton(text = en40, onClick = {}, wrapLabel = true)
                    ActionCardConfirmButton(label = cjk40, chosen = true, onClick = {}, enabled = true)
                }
            }
        }
        assertFalse(wraps("Short"))
        assertTrue(wraps(en40), "button label wraps")
        assertTrue(wraps(cjk40), "confirm button label wraps")
    }
}
