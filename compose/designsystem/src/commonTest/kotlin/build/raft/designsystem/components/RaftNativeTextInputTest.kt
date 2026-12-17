package build.raft.designsystem.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.intl.LocaleList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class RaftNativeTextInputTest {
    private val sampleOptions =
        KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Send,
            showKeyboardOnFocus = false,
            hintLocales = LocaleList("zh-CN,en-US"),
        )

    @Test
    fun disabledReturnsSameKeyboardOptionsWithoutModification() {
        val result = sampleOptions.withRaftNativeTextInput(enabled = false)
        assertSame(sampleOptions, result)
        assertNull(result.platformImeOptions)
        assertEquals(KeyboardCapitalization.Sentences, result.capitalization)
        assertEquals(false, result.autoCorrectEnabled)
        assertEquals(KeyboardType.Email, result.keyboardType)
        assertEquals(ImeAction.Send, result.imeAction)
        assertEquals(false, result.showKeyboardOnFocus)
        assertEquals(LocaleList("zh-CN,en-US"), result.hintLocales)
    }

    @Test
    fun enabledPreservesAllCommonKeyboardOptionsFieldsAndEquality() {
        val first = sampleOptions.withRaftNativeTextInput(enabled = true)
        val second = sampleOptions.withRaftNativeTextInput(enabled = true)
        assertEquals(first, second)
        assertEquals(sampleOptions.capitalization, first.capitalization)
        assertEquals(sampleOptions.autoCorrectEnabled, first.autoCorrectEnabled)
        assertEquals(sampleOptions.keyboardType, first.keyboardType)
        assertEquals(sampleOptions.imeAction, first.imeAction)
        assertEquals(sampleOptions.showKeyboardOnFocus, first.showKeyboardOnFocus)
        assertEquals(sampleOptions.hintLocales, first.hintLocales)
    }
}
