package build.raft.designsystem.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PlatformImeOptions
import androidx.compose.ui.text.input.hasExplicitTextContentType
import androidx.compose.ui.text.input.textContentType
import androidx.compose.ui.text.input.usingNativeTextInput
import androidx.compose.ui.text.intl.LocaleList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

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
    fun nonCredentialFieldDisablesAutofillWhenNativeInputDisabled() {
        val first = sampleOptions.withRaftNativeTextInput(enabled = false)
        val second = sampleOptions.withRaftNativeTextInput(enabled = false)
        val platform = assertNotNull(first.platformImeOptions)
        assertSame(platform, second.platformImeOptions)
        assertEquals(first, second)
        assertFalse(platform.usingNativeTextInput)
        assertTrue(platform.hasExplicitTextContentType)
        assertEquals("", platform.textContentType)
        assertEquals(sampleOptions.capitalization, first.capitalization)
        assertEquals(sampleOptions.autoCorrectEnabled, first.autoCorrectEnabled)
        assertEquals(sampleOptions.keyboardType, first.keyboardType)
        assertEquals(sampleOptions.imeAction, first.imeAction)
        assertEquals(sampleOptions.showKeyboardOnFocus, first.showKeyboardOnFocus)
        assertEquals(sampleOptions.hintLocales, first.hintLocales)
    }

    @Test
    fun nonCredentialFieldDisablesAutofillAndEnablesNativeInputWhenEnabled() {
        val first = sampleOptions.withRaftNativeTextInput(enabled = true)
        val second = sampleOptions.withRaftNativeTextInput(enabled = true)
        val platform = assertNotNull(first.platformImeOptions)
        assertSame(platform, second.platformImeOptions)
        assertEquals(first, second)
        assertTrue(platform.usingNativeTextInput)
        assertTrue(platform.hasExplicitTextContentType)
        assertEquals("", platform.textContentType)
        assertEquals(sampleOptions.capitalization, first.capitalization)
        assertEquals(sampleOptions.autoCorrectEnabled, first.autoCorrectEnabled)
        assertEquals(sampleOptions.keyboardType, first.keyboardType)
        assertEquals(sampleOptions.imeAction, first.imeAction)
        assertEquals(sampleOptions.showKeyboardOnFocus, first.showKeyboardOnFocus)
        assertEquals(sampleOptions.hintLocales, first.hintLocales)
    }

    @Test
    fun credentialFieldsPreserveDefaultAutofillMapping() {
        val credentialTypes =
            listOf(
                KeyboardType.Password,
                KeyboardType.NumberPassword,
                KeyboardType.Email,
                KeyboardType.Phone,
            )
        for (type in credentialTypes) {
            val options = sampleOptions.copy(keyboardType = type)
            val disabled = options.withRaftNativeTextInput(enabled = false)
            assertSame(options, disabled)
            assertNull(disabled.platformImeOptions)

            val enabledFirst = options.withRaftNativeTextInput(enabled = true)
            val enabledSecond = options.withRaftNativeTextInput(enabled = true)
            val platform = assertNotNull(enabledFirst.platformImeOptions)
            assertSame(platform, enabledSecond.platformImeOptions)
            assertTrue(platform.usingNativeTextInput)
            assertFalse(platform.hasExplicitTextContentType)
            assertNull(platform.textContentType)
        }
    }

    @Test
    fun existingPlatformImeOptionsIsPreserved() {
        val custom = PlatformImeOptions { enablesReturnKeyAutomatically(true) }
        val options = sampleOptions.copy(platformImeOptions = custom)

        val disabled = options.withRaftNativeTextInput(enabled = false)
        assertSame(options, disabled)
        assertSame(custom, disabled.platformImeOptions)

        val enabled = options.withRaftNativeTextInput(enabled = true)
        assertSame(options, enabled)
        assertSame(custom, enabled.platformImeOptions)
    }
}
