package build.raft.designsystem.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PlatformImeOptions
import androidx.compose.ui.text.intl.LocaleList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

@OptIn(ExperimentalComposeUiApi::class)
class RaftNativeTextInputIosTest {
    private val sampleOptions =
        KeyboardOptions(
            capitalization = KeyboardCapitalization.Words,
            autoCorrectEnabled = true,
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Search,
            showKeyboardOnFocus = false,
            hintLocales = LocaleList("ja-JP"),
        )

    @Test
    fun enabledAttachesSingletonPlatformImeOptionsAndPreservesFields() {
        val first = sampleOptions.withRaftNativeTextInput(enabled = true)
        val second = sampleOptions.withRaftNativeTextInput(enabled = true)
        assertNotNull(first.platformImeOptions)
        assertSame(first.platformImeOptions, second.platformImeOptions)
        assertEquals(first, second)
        assertEquals(sampleOptions.capitalization, first.capitalization)
        assertEquals(sampleOptions.autoCorrectEnabled, first.autoCorrectEnabled)
        assertEquals(sampleOptions.keyboardType, first.keyboardType)
        assertEquals(sampleOptions.imeAction, first.imeAction)
        assertEquals(sampleOptions.showKeyboardOnFocus, first.showKeyboardOnFocus)
        assertEquals(sampleOptions.hintLocales, first.hintLocales)
    }

    @Test
    fun disabledKeepsPlatformImeOptionsNull() {
        val result = sampleOptions.withRaftNativeTextInput(enabled = false)
        assertSame(sampleOptions, result)
        assertNull(result.platformImeOptions)
    }

    @Test
    fun existingPlatformImeOptionsIsPreservedWhenEnabled() {
        val custom = PlatformImeOptions { enablesReturnKeyAutomatically(true) }
        val options = sampleOptions.copy(platformImeOptions = custom)
        val result = options.withRaftNativeTextInput(enabled = true)
        assertSame(options, result)
        assertSame(custom, result.platformImeOptions)
    }
}
