package build.raft.app

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.hasExplicitTextContentType
import androidx.compose.ui.text.input.textContentType
import androidx.compose.ui.text.input.usingNativeTextInput
import build.raft.designsystem.components.withRaftNativeTextInput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class RaftIosComposerAutofillOptOutIosTest {
    @Test
    fun composerKeyboardOptionsExplicitlyOptOutOfIosAutofillHeuristics() {
        val composerOptions = KeyboardOptions(imeAction = ImeAction.Send)
        val defaultInput = composerOptions.withRaftNativeTextInput(enabled = false)
        val defaultPlatform = assertNotNull(defaultInput.platformImeOptions)
        assertFalse(defaultPlatform.usingNativeTextInput)
        assertTrue(defaultPlatform.hasExplicitTextContentType)
        assertEquals("", defaultPlatform.textContentType)
        assertSame(defaultPlatform, composerOptions.withRaftNativeTextInput(enabled = false).platformImeOptions)

        val nativeInput = composerOptions.withRaftNativeTextInput(enabled = true)
        val nativePlatform = assertNotNull(nativeInput.platformImeOptions)
        assertTrue(nativePlatform.usingNativeTextInput)
        assertTrue(nativePlatform.hasExplicitTextContentType)
        assertEquals("", nativePlatform.textContentType)
        assertSame(nativePlatform, composerOptions.withRaftNativeTextInput(enabled = true).platformImeOptions)
    }

    @Test
    fun twoFactorAndPasswordFieldsKeepIosAutofillEnabled() {
        for (type in listOf(KeyboardType.Password, KeyboardType.NumberPassword, KeyboardType.Email, KeyboardType.Phone)) {
            val options = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Done)
            val defaultInput = options.withRaftNativeTextInput(enabled = false)
            assertNull(defaultInput.platformImeOptions)

            val nativeInput = options.withRaftNativeTextInput(enabled = true)
            val nativePlatform = assertNotNull(nativeInput.platformImeOptions)
            assertTrue(nativePlatform.usingNativeTextInput)
            assertFalse(nativePlatform.hasExplicitTextContentType)
            assertNull(nativePlatform.textContentType)
        }
    }
}
