package build.raft.app

import android.content.Context
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import build.raft.app.nav.RaftStackPageActivity
import build.raft.app.thread.ThreadMessageMenuKeepsComposerFocus
import build.raft.app.thread.key
import build.raft.designsystem.focus.RaftFocusCoordinator
import build.raft.designsystem.focus.RaftFocusRegion
import build.raft.designsystem.focus.RaftFocusRegionHost
import build.raft.designsystem.focus.RaftFocusRequestSource
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl

/**
 * First-principles 3-axis composer/editor IME state model tests
 * (`Window Focus` × `Editor Focus & Cursor` × `Explicit Keyboard-Show Intent`):
 *
 * 1. Focused composer + window focus loss -> regain with default `showKeyboardOnFocus = false`
 *    triggers zero `showSoftInput` / input session; subsequent message-list tap clears focus with
 *    zero keyboard flash.
 * 2. Focused composer with draft + non-end cursor + window focus loss -> regain -> direct tap on
 *    composer starts the input session (`fromTap = true`), opens the keyboard, and preserves draft
 *    text & accepts typing cleanly.
 * 3. Window focus loss (e.g. notification shade) does NOT wipe composer focus, draft text, or
 *    cursor/selection.
 * 4. `Modal(keepsHostKeyboard = true)` (message long-press menu) keeps the composer focused and
 *    retains `FLAG_ALT_FOCUSABLE_IM` across host window focus loss without any retention-token hack.
 * 5. Programmatic explicit keyboard-show intents (`autoFocus = true`, `focusNonce` `RaiseKeyboard`
 *    on both unfocused and already-focused fields, and `ThreadComposerKeyboardHandoff` return from
 *    image editor) arm `showKeyboardOnFocus = true`, start the input session / open the keyboard,
 *    and disarm back to `false` without disposing the running input session, while `FocusOnly`
 *    leaves `showKeyboardOnFocus = false` with zero input session started.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposerImeStateModelUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class RecordingKeyboard : SoftwareKeyboardController {
        var shown = 0
        var hidden = 0

        override fun show() {
            shown += 1
        }

        override fun hide() {
            hidden += 1
        }
    }

    @Test
    fun showKeyboardOnFocusPolicyMatrixAndIntentGenerationTracking() {
        // Default (not suppressed): true on every host so semantic/accessibility focus and
        // connected hardware keyboards establish a platform InputConnection immediately.
        assertTrue(
            raftResolveShowKeyboardOnFocus(
                desktopHost = false,
                hardwareKeyboardConnected = false,
                suppressKeyboardOnFocus = false,
            ),
        )
        // Explicit FocusOnly suppresses soft-keyboard session ONLY on touch-only hosts.
        assertFalse(
            raftResolveShowKeyboardOnFocus(
                desktopHost = false,
                hardwareKeyboardConnected = false,
                suppressKeyboardOnFocus = true,
            ),
        )
        // Hardware keyboard and desktop keep showKeyboardOnFocus = true even on FocusOnly so
        // hardware CJK IME composition works without tapping the screen.
        assertTrue(
            raftResolveShowKeyboardOnFocus(
                desktopHost = false,
                hardwareKeyboardConnected = true,
                suppressKeyboardOnFocus = true,
            ),
        )
        assertTrue(
            raftResolveShowKeyboardOnFocus(
                desktopHost = true,
                hardwareKeyboardConnected = false,
                suppressKeyboardOnFocus = true,
            ),
        )
        assertFalse(
            raftResolveShowKeyboardOnFocus(
                desktopHost = true,
                hardwareKeyboardConnected = true,
                suppressKeyboardOnFocus = false,
                callerOverride = false,
            ),
        )
        assertTrue(
            raftResolveShowKeyboardOnFocus(
                desktopHost = false,
                hardwareKeyboardConnected = false,
                suppressKeyboardOnFocus = true,
                callerOverride = true,
            ),
        )

        val intent = RaftEditorKeyboardIntent()
        assertFalse(intent.suppressKeyboardOnFocus)
        val gen1 = intent.suppressForFocusOnly()
        assertTrue(intent.suppressKeyboardOnFocus)
        val gen2 = intent.clearSuppression()
        assertFalse(intent.suppressKeyboardOnFocus)
        assertTrue(gen2 > gen1)
    }

    // Scenarios 1 & 3: Focused composer establishes a normal input session; window focus loss
    // (floating window / notification shade) parks ONLY the platform session while preserving
    // focus, draft, and cursor; window focus regain + imeAction recomposition stays parked with
    // zero showSoftInput; tapping the message list dismisses focus cleanly and ends the parked
    // tenure so later semantic focus establishes a fresh session.
    @Test
    fun windowFocusLossPreservesDraftAndCursorAndMessageListTapDismissesWithoutKeyboardFlash() =
        runRobolectricComposeUiTest {
            val keyboard = RecordingKeyboard()
            val composerFocus = FocusRequester()
            val fieldState = TextFieldState(initialText = "hello world", initialSelection = TextRange(5))
            var imeAction by mutableStateOf(ImeAction.Default)
            var blurCount = 0
            var hostComposeView: View? = null
            var observedWindowFocused = false

            setContent {
                val view = LocalView.current
                val isWindowFocused = LocalWindowInfo.current.isWindowFocused
                SideEffect {
                    hostComposeView = view
                    observedWindowFocused = isWindowFocused
                }
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    RaftWindowFocusScope {
                        RaftInputFocusDismissHost { focusDismissModifier ->
                            Column(focusDismissModifier.fillMaxSize()) {
                                Box(Modifier.size(1.dp).focusable())
                                Box(
                                    Modifier
                                        .testTag(MESSAGE_LIST)
                                        .fillMaxWidth()
                                        .height(120.dp),
                                )
                                CompositionLocalProvider(LocalRaftEditorIsConversationComposer provides true) {
                                    TextField(
                                        state = fieldState,
                                        modifier = Modifier.testTag(COMPOSER).fillMaxWidth().height(48.dp),
                                        autoFocus = false,
                                        keyboardOptions = KeyboardOptions(imeAction = imeAction),
                                        onBlur = { blurCount++ },
                                        focusRequester = composerFocus,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            val imm = composeRoot.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            var showImeCount = 0
            shadowOf(imm).setSoftInputVisibilityHandler { visible ->
                if (visible) showImeCount++
            }

            runOnIdle {
                dispatchWindowFocus(composeRoot, true)
                composerFocus.requestFocus()
            }
            waitForIdle()

            assertTrue(observedWindowFocused)
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertEquals("hello world", fieldState.text.toString())
            assertEquals(TextRange(5), fieldState.selection)
            assertTrue(
                composeRoot.onCheckIsTextEditor(),
                "normal focus must establish platform input session for accessibility and IME tests",
            )
            assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            val showCountBeforeFloatingWindow = showImeCount
            val keyboardShownBeforeFloatingWindow = keyboard.shown

            // Scenario 3: window focus loss (e.g. notification shade or floating window) parks the
            // platform input session while leaving focus, draft, and non-end cursor intact and
            // never calling SoftwareKeyboardController.hide() on Raft's side.
            runOnIdle { dispatchWindowFocus(composeRoot, false) }
            waitForIdle()
            assertFalse(observedWindowFocused)
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertEquals("hello world", fieldState.text.toString())
            assertEquals(TextRange(5), fieldState.selection)
            assertFalse(composeRoot.onCheckIsTextEditor())
            assertNull(composeRoot.onCreateInputConnection(EditorInfo()))
            assertEquals(0, blurCount)
            assertEquals(0, keyboard.hidden)

            // Scenario 1: window focus regain + imeAction recomposition keeps the session parked
            // and triggers zero showSoftInput or keyboard.show().
            runOnIdle {
                dispatchWindowFocus(composeRoot, true)
                imeAction = ImeAction.Send
            }
            waitForIdle()
            assertTrue(observedWindowFocused)
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertEquals("hello world", fieldState.text.toString())
            assertEquals(TextRange(5), fieldState.selection)
            assertFalse(composeRoot.onCheckIsTextEditor())
            assertNull(composeRoot.onCreateInputConnection(EditorInfo()))
            assertEquals(showCountBeforeFloatingWindow, showImeCount)
            assertEquals(keyboardShownBeforeFloatingWindow, keyboard.shown)

            // Tapping the message list after return dismisses focus cleanly after 2 frames with zero flash.
            onNodeWithTag(MESSAGE_LIST).performTouchInput { click() }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()

            onNodeWithTag(COMPOSER).assertIsNotFocused()
            assertEquals(1, blurCount)
            assertEquals("hello world", fieldState.text.toString())
            assertEquals(showCountBeforeFloatingWindow, showImeCount)
            assertEquals(keyboardShownBeforeFloatingWindow, keyboard.shown)

            // After blur ends the parked tenure, a new semantic focus establishes a fresh session.
            onNodeWithTag(COMPOSER).performSemanticsAction(SemanticsActions.RequestFocus)
            waitForIdle()
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertTrue(
                composeRoot.onCheckIsTextEditor(),
                "semantic RequestFocus after blur must establish a fresh input session",
            )
            assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
        }

    // Scenario 2: Returning from a floating window and tapping directly on the composer wakes the
    // parked platform input session while preserving draft & cursor and allowing live typing.
    @Test
    fun directComposerTapAfterWindowFocusRegainStartsInputSessionAndPreservesDraftAndCursor() =
        runRobolectricComposeUiTest {
            val composerFocus = FocusRequester()
            val fieldState = TextFieldState(initialText = "hello world", initialSelection = TextRange(5))
            var hostComposeView: View? = null

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                RaftWindowFocusScope {
                    RaftInputFocusDismissHost { focusDismissModifier ->
                        Column(focusDismissModifier.fillMaxSize()) {
                            Box(Modifier.size(1.dp).focusable())
                            CompositionLocalProvider(LocalRaftEditorIsConversationComposer provides true) {
                                TextField(
                                    state = fieldState,
                                    modifier = Modifier.testTag(COMPOSER).fillMaxWidth().height(48.dp),
                                    autoFocus = false,
                                    focusRequester = composerFocus,
                                )
                            }
                        }
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)

            runOnIdle {
                dispatchWindowFocus(composeRoot, true)
                composerFocus.requestFocus()
            }
            waitForIdle()
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertTrue(composeRoot.onCheckIsTextEditor())

            // Lose and regain window focus: draft and non-end cursor remain intact, session stays parked.
            runOnIdle { dispatchWindowFocus(composeRoot, false) }
            waitForIdle()
            assertFalse(composeRoot.onCheckIsTextEditor())
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()
            assertEquals("hello world", fieldState.text.toString())
            assertEquals(TextRange(5), fieldState.selection)
            assertFalse(composeRoot.onCheckIsTextEditor())

            // Direct tap wakes the parked session cleanly.
            onNodeWithTag(COMPOSER).performTouchInput { click() }
            waitForIdle()

            onNodeWithTag(COMPOSER).assertIsFocused()
            assertEquals("hello world", fieldState.text.toString())
            assertTrue(composeRoot.onCheckIsTextEditor(), "direct tap must wake platform input session")
            val inputConnection = assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            runOnIdle {
                // Verify continuous typing works through the newly opened InputConnection.
                inputConnection.setSelection(5, 5)
                inputConnection.commitText(",", 1)
            }
            waitForIdle()
            assertEquals("hello, world", fieldState.text.toString())
            assertEquals(TextRange(6), fieldState.selection)
        }

    // Scenario 2b: After a prior tap starts an active platform input session (onCheckIsTextEditor ==
    // true), external window focus loss parks ONLY the inner platform session (onCheckIsTextEditor
    // becomes false, closing Android IMMS's floating-window flash hole) without wiping editor focus,
    // draft text, or cursor. Window focus regain + keyboardOptions recomposition keeps it parked
    // (zero IMMS / Compose flash), and tapping the composer again wakes & restarts the platform
    // session via SoftwareKeyboardController.show() with live typing restored.
    @Test
    fun priorTapSessionParksOnExternalWindowFocusLossAndWakesOnComposerTap() =
        runRobolectricComposeUiTest {
            val keyboard = RecordingKeyboard()
            val fieldState = TextFieldState(initialText = "hello world", initialSelection = TextRange(5))
            var imeAction by mutableStateOf(ImeAction.Default)
            var hostComposeView: View? = null

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    RaftWindowFocusScope {
                        RaftInputFocusDismissHost { focusDismissModifier ->
                            Column(focusDismissModifier.fillMaxSize()) {
                                Box(Modifier.size(1.dp).focusable())
                                Box(
                                    Modifier
                                        .testTag(MESSAGE_LIST)
                                        .fillMaxWidth()
                                        .height(120.dp),
                                )
                                CompositionLocalProvider(LocalRaftEditorIsConversationComposer provides true) {
                                    TextField(
                                        state = fieldState,
                                        modifier = Modifier.testTag(COMPOSER).fillMaxWidth().height(48.dp),
                                        autoFocus = false,
                                        keyboardOptions = KeyboardOptions(imeAction = imeAction),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            val imm = composeRoot.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            var showImeCount = 0
            shadowOf(imm).setSoftInputVisibilityHandler { visible ->
                if (visible) showImeCount++
            }

            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()

            // Initial user tap starts the platform input session (fromTap = true).
            onNodeWithTag(COMPOSER).performTouchInput { click() }
            waitForIdle()
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertTrue(composeRoot.onCheckIsTextEditor())
            assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            val selectionAfterInitialTap = fieldState.selection
            val showCountAfterInitialTap = showImeCount
            val keyboardShownAfterInitialTap = keyboard.shown

            // External window focus loss (floating window / notification shade): parks ONLY the
            // inner platform session (onCheckIsTextEditor == false) while preserving focus, draft,
            // and cursor.
            runOnIdle { dispatchWindowFocus(composeRoot, false) }
            waitForIdle()
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertEquals("hello world", fieldState.text.toString())
            assertEquals(selectionAfterInitialTap, fieldState.selection)
            assertFalse(
                composeRoot.onCheckIsTextEditor(),
                "external window focus loss must release platform input session so IMMS sees no editor",
            )
            assertNull(composeRoot.onCreateInputConnection(EditorInfo()))

            // Window focus regain + keyboardOptions recomposition keeps the platform session parked
            // (zero IMMS / Compose flash when returning from a floating window).
            runOnIdle {
                dispatchWindowFocus(composeRoot, true)
                imeAction = ImeAction.Send
            }
            waitForIdle()

            onNodeWithTag(COMPOSER).assertIsFocused()
            assertEquals("hello world", fieldState.text.toString())
            assertEquals(selectionAfterInitialTap, fieldState.selection)
            assertFalse(
                composeRoot.onCheckIsTextEditor(),
                "window focus regain must stay parked until explicit tap or keyboard intent",
            )
            assertNull(composeRoot.onCreateInputConnection(EditorInfo()))
            assertEquals(showCountAfterInitialTap, showImeCount)
            assertEquals(keyboardShownAfterInitialTap, keyboard.shown)

            // Subsequent direct single tap on the composer invokes SoftwareKeyboardController.show(),
            // waking the parked session and re-creating a working InputConnection cleanly.
            mainClock.advanceTimeBy(600L)
            onNodeWithTag(COMPOSER).performTouchInput { click() }
            waitForIdle()
            assertEquals(keyboardShownAfterInitialTap + 1, keyboard.shown)
            assertTrue(
                composeRoot.onCheckIsTextEditor(),
                "tapping composer after return must wake and restart platform input session",
            )
            val wokenConnection = assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            runOnIdle {
                wokenConnection.setSelection(5, 5)
                wokenConnection.commitText("!", 1)
            }
            waitForIdle()
            assertEquals("hello! world", fieldState.text.toString())
            assertEquals(TextRange(6), fieldState.selection)

            // Second floating-window trip -> return -> message-list tap blurs cleanly while parked.
            runOnIdle { dispatchWindowFocus(composeRoot, false) }
            waitForIdle()
            assertFalse(composeRoot.onCheckIsTextEditor())
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()
            assertFalse(composeRoot.onCheckIsTextEditor())

            onNodeWithTag(MESSAGE_LIST).performTouchInput { click() }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()
            onNodeWithTag(COMPOSER).assertIsNotFocused()
            assertFalse(composeRoot.onCheckIsTextEditor())
            assertEquals("hello! world", fieldState.text.toString())
        }

    // #proj-mobile:#734 (Pixel 8, Android 17): the keyboard's own language picker / keyboard
    // switcher is a separate window that takes window focus while the keyboard stays on Raft's
    // window. Window-focus loss while the host window still shows the keyboard must keep the input
    // session (no hide, no restart), or the picker closes right after it opens. Once the keyboard
    // leaves this window while it is still unfocused (a real switch away), the session parks as
    // before.
    @Test
    fun windowFocusLossWhileHostKeyboardShowsKeepsInputSessionUntilKeyboardLeaves() =
        runRobolectricComposeUiTest {
            val keyboard = RecordingKeyboard()
            val fieldState = TextFieldState(initialText = "hi", initialSelection = TextRange(2))
            var hostImeVisible by mutableStateOf(false)
            var hostComposeView: View? = null

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    RaftWindowFocusScope(hostImeVisible = { hostImeVisible }) {
                        RaftInputFocusDismissHost { focusDismissModifier ->
                            Column(focusDismissModifier.fillMaxSize()) {
                                Box(Modifier.size(1.dp).focusable())
                                CompositionLocalProvider(LocalRaftEditorIsConversationComposer provides true) {
                                    TextField(
                                        state = fieldState,
                                        modifier = Modifier.testTag(COMPOSER).fillMaxWidth().height(48.dp),
                                        autoFocus = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            val imm = composeRoot.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            var hideImeCount = 0
            shadowOf(imm).setSoftInputVisibilityHandler { visible ->
                if (!visible) hideImeCount++
            }
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()

            onNodeWithTag(COMPOSER).performTouchInput { click() }
            waitForIdle()
            runOnIdle { hostImeVisible = true }
            waitForIdle()
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertTrue(composeRoot.onCheckIsTextEditor())
            val connection = assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            val hidesBeforePicker = hideImeCount
            val keyboardHidesBeforePicker = keyboard.hidden

            // Language picker opens: window focus goes, the keyboard stays on this window.
            runOnIdle { dispatchWindowFocus(composeRoot, false) }
            waitForIdle()
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertTrue(
                composeRoot.onCheckIsTextEditor(),
                "window focus loss while the host keyboard shows must keep the platform input session",
            )
            assertEquals(hidesBeforePicker, hideImeCount, "the keyboard must not be hidden")
            assertEquals(keyboardHidesBeforePicker, keyboard.hidden)

            // Picker closes (language picked): window focus returns, typing goes on in the same session.
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()
            assertTrue(composeRoot.onCheckIsTextEditor())
            runOnIdle { connection.commitText("!", 1) }
            waitForIdle()
            assertEquals("hi!", fieldState.text.toString())
            assertEquals(hidesBeforePicker, hideImeCount)

            // A real switch away: window focus goes, then the keyboard leaves this window while it
            // is still unfocused -> the session parks before focus returns (#5773 behaviour kept).
            runOnIdle { dispatchWindowFocus(composeRoot, false) }
            waitForIdle()
            assertTrue(composeRoot.onCheckIsTextEditor())
            runOnIdle { hostImeVisible = false }
            waitForIdle()
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertFalse(composeRoot.onCheckIsTextEditor())
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()
            assertFalse(composeRoot.onCheckIsTextEditor(), "regain after a real switch away stays parked")
            assertEquals("hi!", fieldState.text.toString())
        }

    // Scenario 2c: Desktop host passes InterceptPlatformTextInput straight through untouched, and
    // child Dialog TextFields (their own AndroidComposeView) are never parked by host window loss.
    @Test
    fun desktopHostPassesPlatformInputGateThroughAndDialogTextFieldIsIsolatedFromHostLoss() =
        runRobolectricComposeUiTest {
            // 1. Desktop host (desktopHost = true): platform input session stays live across window loss.
            val desktopRetention = RaftHostKeyboardRetentionState()
            val desktopFocus = FocusRequester()
            var hostComposeView: View? = null

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                RaftWindowPlatformInputGateScope(
                    desktopHost = true,
                    hostKeyboardRetention = desktopRetention,
                ) {
                    TextField(
                        modifier = Modifier.testTag(COMPOSER).fillMaxWidth().height(48.dp),
                        value = "desktop draft",
                        autoFocus = false,
                        onValueChange = {},
                        keyboardOptions = KeyboardOptions(showKeyboardOnFocus = true),
                        focusRequester = desktopFocus,
                    )
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            runOnIdle {
                dispatchWindowFocus(composeRoot, true)
                desktopFocus.requestFocus()
            }
            waitForIdle()
            assertTrue(composeRoot.onCheckIsTextEditor())

            runOnIdle { dispatchWindowFocus(composeRoot, false) }
            waitForIdle()
            assertTrue(
                composeRoot.onCheckIsTextEditor(),
                "desktop host must pass platform text input straight through untouched",
            )
        }

    @Test
    fun dialogWithOwnTextFieldIsNotParkedWhenHostWindowLosesFocus() =
        runRobolectricComposeUiTest {
            var showDialog by mutableStateOf(false)
            var hostComposeView: View? = null
            var dialogComposeView: View? = null
            var hostGate: RaftWindowPlatformInputGate? = null

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                RaftWindowFocusScope {
                    val gate = LocalRaftWindowPlatformInputGate.current
                    SideEffect { hostGate = gate }
                    Box(Modifier.fillMaxSize())
                    if (showDialog) {
                        Modal(onWillDismiss = { showDialog = false }, keepsHostKeyboard = false) {
                            val modalView = LocalView.current
                            SideEffect { dialogComposeView = modalView }
                            TextField(
                                modifier = Modifier.testTag(DIALOG_FIELD).fillMaxWidth().height(48.dp),
                                value = "dialog text",
                                autoFocus = true,
                                onValueChange = {},
                            )
                        }
                    }
                }
            }

            waitForIdle()
            val hostRoot = checkNotNull(hostComposeView)
            val gate = checkNotNull(hostGate)
            runOnIdle {
                dispatchWindowFocus(hostRoot, true)
                showDialog = true
            }
            waitForIdle()
            val dialogRoot = checkNotNull(dialogComposeView)
            // Simulate Android Dialog gaining window focus before autoFocus completes, then verify
            // a subsequent host Activity window-focus loss never parks the Dialog's own input session.
            runOnIdle { dispatchWindowFocus(dialogRoot, true) }
            mainClock.advanceTimeBy(150L)
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()

            onNodeWithTag(DIALOG_FIELD).assertIsFocused()
            assertTrue(dialogRoot.onCheckIsTextEditor(), "Dialog TextField autoFocus must start session")
            assertFalse(
                gate.hasActiveHostSession,
                "child Dialog platform input session must not count as a host window session",
            )

            // Host Activity loses window focus to the Dialog (or external window).
            runOnIdle { dispatchWindowFocus(hostRoot, false) }
            waitForIdle()

            onNodeWithTag(DIALOG_FIELD).assertIsFocused()
            assertTrue(
                dialogRoot.onCheckIsTextEditor(),
                "child Dialog TextField must not be parked by host Activity window focus loss",
            )
            assertNotNull(dialogRoot.onCreateInputConnection(EditorInfo()))
        }

    // Scenario 4: Modal(keepsHostKeyboard = true) (message long-press menu) preserves composer focus
    // and FLAG_ALT_FOCUSABLE_IM across host window focus loss without any retention-token bridge.
    @Test
    fun messageMenuKeepsHostKeyboardAndComposerFocusAcrossHostWindowFocusLoss() =
        runRobolectricComposeUiTest {
            val composerFocus = FocusRequester()
            var menuMessageId by mutableStateOf<String?>(null)
            var blurCount = 0
            var hostComposeView: View? = null

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                RaftWindowFocusScope {
                    RaftInputFocusDismissHost { focusDismissModifier ->
                        Column(focusDismissModifier.fillMaxSize()) {
                            Box(Modifier.size(1.dp).focusable())
                            Box(
                                Modifier
                                    .testTag(MESSAGE_LIST)
                                    .fillMaxWidth()
                                    .height(120.dp)
                                    .combinedClickable(onClick = {}, onLongClick = { menuMessageId = "m-1" }),
                            )
                            CompositionLocalProvider(LocalRaftEditorIsConversationComposer provides true) {
                                TextField(
                                    modifier = Modifier.testTag(COMPOSER).fillMaxWidth().height(48.dp),
                                    value = "draft",
                                    autoFocus = false,
                                    onValueChange = {},
                                    onBlur = { blurCount++ },
                                    focusRequester = composerFocus,
                                )
                            }
                        }
                        menuMessageId?.let { messageId ->
                            ThreadMessageMenuKeepsComposerFocus(messageId)
                            RaftModalAnchoredPopover(
                                anchor = remember { RaftPopoverAnchor.forRootOffset(Offset(40f, 60f)) },
                                contentSize = Size(200f, 120f),
                                onDismiss = { menuMessageId = null },
                                dismissActivationDelayMillis = 0,
                                keepsHostKeyboard = true,
                            ) {
                                Box(Modifier.testTag(MENU).size(100.dp, 60.dp))
                            }
                        }
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()
            // Start an active platform input session via direct tap before opening the menu.
            onNodeWithTag(COMPOSER).performTouchInput { click() }
            waitForIdle()
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertTrue(composeRoot.onCheckIsTextEditor(), "tapped composer must have live platform session")

            onNodeWithTag(MESSAGE_LIST).performTouchInput { longClick() }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()

            // Simulate the Android Dialog window taking window focus from the host Activity.
            runOnIdle { dispatchWindowFocus(composeRoot, false) }
            waitForIdle()

            onNodeWithTag(MENU).assertExists()
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertTrue(
                composeRoot.onCheckIsTextEditor(),
                "keepsHostKeyboard modal must NOT cancel or park the host platform input session",
            )
            assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            assertEquals(0, blurCount)
            val menuWindow = assertNotNull(ShadowDialog.getLatestDialog()?.window)
            assertTrue(
                menuWindow.attributes.flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM != 0,
                "keepsHostKeyboard modal must declare FLAG_ALT_FOCUSABLE_IM",
            )

            // Dismissing the menu releases keepsHostKeyboard a frame BEFORE Dialog teardown returns
            // host window focus: edge-triggered gate must keep the platform session live across both.
            runOnIdle { menuMessageId = null }
            waitForIdle()
            assertTrue(
                composeRoot.onCheckIsTextEditor(),
                "releasing keepsHostKeyboard before host window focus returns must not park session",
            )
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertTrue(composeRoot.onCheckIsTextEditor())
            assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            assertEquals(0, blurCount)
        }

    // Scenario 5a: TextField(autoFocus = true) arms showKeyboardOnFocus = true, starts the input
    // session, and disarms cleanly back to false without disposing the active session.
    @Test
    fun autoFocusTextFieldArmsStartsInputSessionAndDisarmsWithoutDroppingSession() =
        runRobolectricComposeUiTest {
            val keyboardIntent = RaftEditorKeyboardIntent()
            val keyboard = RecordingKeyboard()
            var hostComposeView: View? = null

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    RaftWindowFocusScope {
                        TextField(
                            modifier = Modifier.testTag(AUTOFOCUS_FIELD).fillMaxWidth().height(48.dp),
                            value = "",
                            autoFocus = true,
                            onValueChange = {},
                            keyboardIntent = keyboardIntent,
                        )
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            mainClock.advanceTimeBy(150L)
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()

            onNodeWithTag(AUTOFOCUS_FIELD).assertIsFocused()
            assertTrue(composeRoot.onCheckIsTextEditor(), "autoFocus must start the input session")
            assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            assertEquals(1, keyboard.shown)
            assertFalse(keyboardIntent.suppressKeyboardOnFocus)
            assertTrue(composeRoot.onCheckIsTextEditor())
            assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
        }

    // Scenario 5b: ThreadComposerContentLeaf FocusOnly leaves input session closed; RaiseKeyboard
    // (including when already focused) and ThreadComposerKeyboardHandoff return open the keyboard
    // and disarm back to false without dropping the active session.
    @Test
    fun composerFocusNonceAndKeyboardHandoffArmDisarmAndDistinguishFocusOnlyFromRaiseKeyboard() =
        runRobolectricComposeUiTest {
            val keyboard = RecordingKeyboard()
            val coordinator = RaftFocusCoordinator()
            var composerState by mutableStateOf(ThreadComposerUiState(instanceId = "conv-ime-model"))
            var covered by mutableStateOf(false)
            var handoff: ThreadComposerKeyboardHandoff? = null
            var hostComposeView: View? = null

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                RaftTheme(appearance = RaftAppearance.Light) {
                    val portal = remember { ThreadComposerSuggestionPortalState() }
                    CompositionLocalProvider(
                        LocalSoftwareKeyboardController provides keyboard,
                        LocalThreadComposerSuggestionPortal provides portal,
                    ) {
                        RaftWindowFocusScope(coordinator = coordinator) {
                            RaftStackPageActivity(resumed = !covered) {
                                handoff =
                                    rememberThreadComposerKeyboardHandoff(key = "thread-ime-model") {
                                        composerState =
                                            composerState.copy(
                                                focusRequestNonce = composerState.focusRequestNonce + 1,
                                                focusRequestMeta =
                                                    ThreadComposerFocusRequestMeta(
                                                        source = RaftFocusRequestSource.User("request_focus"),
                                                        keyboardMode = ThreadComposerFocusRequestKeyboardMode.RaiseKeyboard,
                                                    ),
                                            )
                                    }
                                Column(Modifier.fillMaxSize()) {
                                    Box(Modifier.size(1.dp).focusable())
                                    RaftFocusRegionHost(RaftFocusRegion.Conversation) {
                                        val focusOnOpen =
                                            rememberComposerFocusOnOpen(
                                                policy = true,
                                                shown = true,
                                                yieldsToSideThread = false,
                                                opensOnMessage = true,
                                            )
                                        ThreadComposerContent(
                                            surface = ThreadComposerSurface(channelId = "c-ime"),
                                            state = composerState,
                                            onEvent = { _, _, _, _ -> },
                                            onKeyboardHeightChange = {},
                                            contentPaddingTop = 0.dp,
                                            contentPaddingBottom = 0.dp,
                                            attachmentPreviewEnabled = true,
                                            autofocusOnOpen = focusOnOpen,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()
            assertFalse(coordinator.anyComposerFocused)
            assertFalse(composeRoot.onCheckIsTextEditor())

            // 1. FocusOnly focuses the composer WITHOUT starting an input session or raising IME
            // on a touch-only host.
            runOnIdle {
                composerState =
                    composerState.copy(
                        focusRequestNonce = composerState.focusRequestNonce + 1,
                        focusRequestMeta =
                            ThreadComposerFocusRequestMeta(
                                source = RaftFocusRequestSource.User("focus_only_test"),
                                keyboardMode = ThreadComposerFocusRequestKeyboardMode.FocusOnly,
                            ),
                    )
            }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()
            assertTrue(coordinator.anyComposerFocused, "FocusOnly must focus composer")
            assertFalse(composeRoot.onCheckIsTextEditor(), "FocusOnly must not start input session on touch-only host")
            assertNull(composeRoot.onCreateInputConnection(EditorInfo()))
            assertEquals(0, keyboard.shown)

            // 2. Explicit RaiseKeyboard (e.g. Reply / Quote) while ALREADY focused clears
            // suppression, starts the input session, and opens IME cleanly.
            runOnIdle {
                composerState =
                    composerState.copy(
                        focusRequestNonce = composerState.focusRequestNonce + 1,
                        focusRequestMeta =
                            ThreadComposerFocusRequestMeta(
                                source = RaftFocusRequestSource.User("append_quote"),
                                keyboardMode = ThreadComposerFocusRequestKeyboardMode.RaiseKeyboard,
                            ),
                    )
            }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()
            assertTrue(coordinator.anyComposerFocused)
            assertTrue(composeRoot.onCheckIsTextEditor(), "already-focused RaiseKeyboard must start input session")
            assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            assertEquals(1, keyboard.shown)

            // 3. ThreadComposerKeyboardHandoff trip to image editor and back: puts keyboard down
            // while editor is open, then brings focus + input session + keyboard back on return.
            val activeHandoff = assertNotNull(handoff)
            runOnIdle {
                activeHandoff.leave(keyboardOpen = true)
                activeHandoff.pageOpened()
                activeHandoff.settle()
                covered = true
            }
            waitForIdle()
            assertFalse(coordinator.anyComposerFocused)
            assertFalse(composeRoot.onCheckIsTextEditor())
            assertEquals(1, keyboard.hidden)

            runOnIdle { covered = false }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()
            assertTrue(coordinator.anyComposerFocused, "handoff return must refocus composer")
            assertTrue(composeRoot.onCheckIsTextEditor(), "handoff return must restart input session")
            assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            assertEquals(2, keyboard.shown)
        }

    // Scenario 6a: Accessibility / semantic RequestFocus on a touch host must establish a live
    // platform text input session and working InputConnection immediately.
    @Test
    fun semanticRequestFocusEstablishesInputSessionOnTouchHost() =
        runRobolectricComposeUiTest {
            val fieldState = TextFieldState(initialText = "")
            var hostComposeView: View? = null

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                RaftWindowFocusScope {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.size(1.dp).focusable())
                        CompositionLocalProvider(LocalRaftEditorIsConversationComposer provides true) {
                            TextField(
                                state = fieldState,
                                modifier = Modifier.testTag(COMPOSER).fillMaxWidth().height(48.dp),
                                autoFocus = false,
                            )
                        }
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()

            onNodeWithTag(COMPOSER).performSemanticsAction(SemanticsActions.RequestFocus)
            waitForIdle()
            onNodeWithTag(COMPOSER).assertIsFocused()
            assertTrue(
                composeRoot.onCheckIsTextEditor(),
                "SemanticsActions.RequestFocus must start platform text input session",
            )
            val connection = assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            runOnIdle {
                assertTrue(connection.setComposingText("ni", 1))
                assertTrue(connection.commitText("你好", 1))
            }
            waitForIdle()
            assertEquals("你好", fieldState.text.toString())
        }

    // Scenario 6b: When a hardware keyboard is connected on Android, FocusOnly still establishes a
    // platform text input session so hardware-keyboard CJK IME composition works without tapping.
    @Test
    @Config(qualifiers = "keysexposed-qwerty")
    fun hardwareKeyboardFocusOnlyEstablishesInputSessionWithoutCallingShow() =
        runRobolectricComposeUiTest {
            val keyboard = RecordingKeyboard()
            val coordinator = RaftFocusCoordinator()
            var composerState by mutableStateOf(ThreadComposerUiState(instanceId = "conv-hw-ime"))
            var hostComposeView: View? = null

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                RaftTheme(appearance = RaftAppearance.Light) {
                    val portal = remember { ThreadComposerSuggestionPortalState() }
                    CompositionLocalProvider(
                        LocalSoftwareKeyboardController provides keyboard,
                        LocalThreadComposerSuggestionPortal provides portal,
                    ) {
                        RaftWindowFocusScope(coordinator = coordinator) {
                            Column(Modifier.fillMaxSize()) {
                                Box(Modifier.size(1.dp).focusable())
                                RaftFocusRegionHost(RaftFocusRegion.Conversation) {
                                    val focusOnOpen =
                                        rememberComposerFocusOnOpen(
                                            policy = true,
                                            shown = true,
                                            yieldsToSideThread = false,
                                            opensOnMessage = true,
                                        )
                                    ThreadComposerContent(
                                        surface = ThreadComposerSurface(channelId = "c-hw-ime"),
                                        state = composerState,
                                        onEvent = { _, _, _, _ -> },
                                        onKeyboardHeightChange = {},
                                        contentPaddingTop = 0.dp,
                                        contentPaddingBottom = 0.dp,
                                        attachmentPreviewEnabled = true,
                                        autofocusOnOpen = focusOnOpen,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()

            runOnIdle {
                composerState =
                    composerState.copy(
                        focusRequestNonce = composerState.focusRequestNonce + 1,
                        focusRequestMeta =
                            ThreadComposerFocusRequestMeta(
                                source = RaftFocusRequestSource.User("hw_focus_only"),
                                keyboardMode = ThreadComposerFocusRequestKeyboardMode.FocusOnly,
                            ),
                    )
            }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()

            assertTrue(coordinator.anyComposerFocused)
            assertEquals(0, keyboard.shown)
            assertTrue(
                composeRoot.onCheckIsTextEditor(),
                "hardware keyboard FocusOnly must establish InputConnection for CJK IME",
            )
            assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
        }

    @Test
    fun focusWithKeyboardPreservesSuppressionWhenSessionAlreadyActiveAndClearsWhenIdle() =
        runTest {
            val keyboard = RecordingKeyboard()
            val intent = RaftEditorKeyboardIntent()
            var frameWaits = 0
            val frameClock =
                object : MonotonicFrameClock {
                    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                        frameWaits += 1
                        return onFrame(0L)
                    }
                }

            withContext(frameClock) {
                val suppressedGen = intent.suppressForFocusOnly()
                assertTrue(intent.suppressKeyboardOnFocus)

                // Active platform input session: preserve suppression (no KeyboardOptions flip,
                // no frame wait) while advancing generation and still calling show().
                intent.focusWithKeyboard(
                    focusRequester = FocusRequester(),
                    softwareKeyboardController = keyboard,
                    hasActiveSession = { true },
                )
                assertTrue(intent.suppressKeyboardOnFocus)
                assertTrue(intent.requestGeneration > suppressedGen)
                assertEquals(0, frameWaits)
                assertEquals(1, keyboard.shown)

                // No active platform input session (e.g. FocusOnly -> RaiseKeyboard with no prior
                // tap): clear suppression, wait one frame to commit showKeyboardOnFocus = true,
                // and call show().
                val beforeClearGen = intent.requestGeneration
                intent.focusWithKeyboard(
                    focusRequester = FocusRequester(),
                    softwareKeyboardController = keyboard,
                    hasActiveSession = { false },
                )
                assertFalse(intent.suppressKeyboardOnFocus)
                assertTrue(intent.requestGeneration > beforeClearGen)
                assertEquals(1, frameWaits)
                assertEquals(2, keyboard.shown)
            }
        }

    // Hands aabc7fcf: after voice dictation focuses the composer via focusWithoutKeyboard
    // (suppressKeyboardOnFocus = true), the first direct tap starts a live PlatformTextInputSession
    // without invoking SoftwareKeyboardController.show(). A second direct tap to move the cursor
    // mid-edit AND a composer-card focusWithKeyboard tap must keep that exact live session running
    // (zero teardown/restart, zero blur) instead of flipping showKeyboardOnFocus false -> true
    // mid-session. Also exercises the full hasActiveHostSession lifecycle (idle -> active ->
    // parked -> woken -> blurred/exited).
    @Test
    fun postVoiceDictationDirectTapAndCardTapKeepLiveInputSessionWithoutRestart() =
        runRobolectricComposeUiTest {
            val keyboard = RecordingKeyboard()
            val composerFocus = FocusRequester()
            val keyboardIntent = RaftEditorKeyboardIntent()
            val fieldState = TextFieldState(initialText = "dictated draft text", initialSelection = TextRange(19))
            var blurCount = 0
            var sessionStarts = 0
            var sessionDisposals = 0
            var hostComposeView: View? = null
            var hostGate: RaftWindowPlatformInputGate? = null
            var scopedKeyboardController: SoftwareKeyboardController? = null
            var uiScope: CoroutineScope? = null

            val countingInterceptor =
                object : PlatformTextInputInterceptor {
                    override suspend fun interceptStartInputMethod(
                        request: PlatformTextInputMethodRequest,
                        nextHandler: PlatformTextInputSession,
                    ): Nothing {
                        sessionStarts += 1
                        try {
                            nextHandler.startInputMethod(request)
                        } finally {
                            sessionDisposals += 1
                        }
                    }
                }

            setContent {
                val view = LocalView.current
                val scope = rememberCoroutineScope()
                SideEffect {
                    hostComposeView = view
                    uiScope = scope
                }
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    RaftWindowFocusScope {
                        val gate = LocalRaftWindowPlatformInputGate.current
                        val wrappedKeyboard = LocalSoftwareKeyboardController.current
                        SideEffect {
                            hostGate = gate
                            scopedKeyboardController = wrappedKeyboard
                        }
                        RaftInputFocusDismissHost { focusDismissModifier ->
                            Column(focusDismissModifier.fillMaxSize()) {
                                Box(Modifier.size(1.dp).focusable())
                                Box(
                                    Modifier
                                        .testTag(MESSAGE_LIST)
                                        .fillMaxWidth()
                                        .height(120.dp),
                                )
                                InterceptPlatformTextInput(interceptor = countingInterceptor) {
                                    CompositionLocalProvider(LocalRaftEditorIsConversationComposer provides true) {
                                        TextField(
                                            state = fieldState,
                                            modifier = Modifier.testTag(COMPOSER).fillMaxWidth().height(48.dp),
                                            autoFocus = false,
                                            onBlur = { blurCount++ },
                                            focusRequester = composerFocus,
                                            keyboardIntent = keyboardIntent,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            val gate = checkNotNull(hostGate)
            val scope = checkNotNull(uiScope)
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()

            // Idle: no host platform session yet.
            assertFalse(gate.hasActiveHostSession)
            assertFalse(gate.isParked)

            // 1. Voice dictation starts on unfocused composer -> focusWithoutKeyboard: focused with
            //    caret, suppressKeyboardOnFocus = true, zero platform input session.
            runOnIdle {
                scope.launch {
                    keyboardIntent.focusWithoutKeyboard(composerFocus)
                }
            }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()

            onNodeWithTag(COMPOSER).assertIsFocused()
            assertTrue(keyboardIntent.suppressKeyboardOnFocus)
            assertFalse(composeRoot.onCheckIsTextEditor())
            assertNull(composeRoot.onCreateInputConnection(EditorInfo()))
            assertFalse(gate.hasActiveHostSession)
            assertEquals(0, sessionStarts)
            assertEquals(0, sessionDisposals)
            assertEquals(0, keyboard.shown)

            // 2. Dictation finishes; user's first direct tap on BasicTextField starts the platform
            //    input session (fromTap = true) and live editing works.
            onNodeWithTag(COMPOSER).performTouchInput { click() }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()

            onNodeWithTag(COMPOSER).assertIsFocused()
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            assertTrue(gate.hasActiveHostSession)
            assertFalse(gate.isParked)
            assertTrue(composeRoot.onCheckIsTextEditor())
            assertTrue(keyboardIntent.suppressKeyboardOnFocus)
            val conn1 = assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            runOnIdle {
                conn1.setSelection(8, 8)
                conn1.commitText("!", 1)
            }
            waitForIdle()
            assertEquals("dictated! draft text", fieldState.text.toString())

            // 3. Second direct tap inside BasicTextField (moving cursor mid-edit, past double-tap
            //    timeout) invokes wrappedKeyboardController.show() -> gate.notifyKeyboardShow().
            //    Must keep suppressKeyboardOnFocus untouched and NEVER dispose/restart the session.
            val shownBeforeSecondTap = keyboard.shown
            mainClock.advanceTimeBy(600L)
            onNodeWithTag(COMPOSER).performTouchInput { click() }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()

            assertEquals(shownBeforeSecondTap + 1, keyboard.shown)
            assertEquals(1, sessionStarts, "second direct tap must not restart platform input session")
            assertEquals(0, sessionDisposals, "second direct tap must not dispose platform input session")
            assertEquals(0, blurCount)
            assertTrue(gate.hasActiveHostSession)
            assertTrue(keyboardIntent.suppressKeyboardOnFocus)
            assertTrue(composeRoot.onCheckIsTextEditor())

            // 4. Subsequent composer-card blank-area focusWithKeyboard tap keeps the exact same
            //    live session running without teardown/restart, and typing still works on conn1.
            val shownBeforeCardTap = keyboard.shown
            runOnIdle {
                scope.launch {
                    keyboardIntent.focusWithKeyboard(
                        focusRequester = composerFocus,
                        softwareKeyboardController = scopedKeyboardController,
                        hasActiveSession = { gate.hasActiveHostSession },
                    )
                }
            }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()

            assertEquals(shownBeforeCardTap + 1, keyboard.shown)
            assertEquals(1, sessionStarts, "composer-card focusWithKeyboard must not restart live session")
            assertEquals(0, sessionDisposals, "composer-card focusWithKeyboard must not dispose live session")
            assertEquals(0, blurCount)
            assertTrue(gate.hasActiveHostSession)
            assertTrue(keyboardIntent.suppressKeyboardOnFocus)
            assertTrue(composeRoot.onCheckIsTextEditor())
            runOnIdle {
                conn1.setSelection(9, 9)
                conn1.commitText("?", 1)
            }
            waitForIdle()
            assertEquals("dictated!? draft text", fieldState.text.toString())

            // 5. External window focus loss -> regain -> tap while still suppressed parks and wakes
            //    the exact same outer session cleanly without a second teardown/restart on wake.
            runOnIdle { dispatchWindowFocus(composeRoot, false) }
            waitForIdle()
            assertTrue(gate.isParked)
            assertTrue(gate.hasActiveHostSession)
            assertFalse(composeRoot.onCheckIsTextEditor())

            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()
            assertTrue(gate.isParked)
            assertTrue(gate.hasActiveHostSession)
            assertFalse(composeRoot.onCheckIsTextEditor())

            mainClock.advanceTimeBy(600L)
            onNodeWithTag(COMPOSER).performTouchInput { click() }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()
            assertFalse(gate.isParked)
            assertTrue(gate.hasActiveHostSession)
            assertTrue(composeRoot.onCheckIsTextEditor())
            assertEquals(1, sessionStarts, "waking parked session while suppressed must not restart outer session")
            assertEquals(0, sessionDisposals)
            assertEquals(0, blurCount)

            // 6. Blurring the composer clears suppressKeyboardOnFocus and exits the host session;
            //    subsequent semantic RequestFocus establishes a fresh session cleanly.
            onNodeWithTag(MESSAGE_LIST).performTouchInput { click() }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()

            onNodeWithTag(COMPOSER).assertIsNotFocused()
            assertEquals(1, blurCount)
            assertFalse(keyboardIntent.suppressKeyboardOnFocus)
            assertFalse(gate.hasActiveHostSession)
            assertFalse(gate.isParked)
            assertEquals(1, sessionDisposals)
            assertFalse(composeRoot.onCheckIsTextEditor())

            onNodeWithTag(COMPOSER).performSemanticsAction(SemanticsActions.RequestFocus)
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()

            onNodeWithTag(COMPOSER).assertIsFocused()
            assertEquals(2, sessionStarts)
            assertEquals(1, sessionDisposals)
            assertTrue(gate.hasActiveHostSession)
            assertTrue(composeRoot.onCheckIsTextEditor())
            val conn2 = assertNotNull(composeRoot.onCreateInputConnection(EditorInfo()))
            runOnIdle {
                conn2.setSelection(fieldState.text.length, fieldState.text.length)
                conn2.commitText(".", 1)
            }
            waitForIdle()
            assertEquals("dictated!? draft text.", fieldState.text.toString())
        }

    // End-to-end ThreadComposerContent regression test for Hands aabc7fcf covering the real
    // ThreadComposerPage blank-area card tap (.clickable -> composerKeyboardIntent.focusWithKeyboard)
    // and mid-edit direct BasicTextField taps after a FocusOnly (voice dictation) focus.
    @Test
    fun threadComposerPostFocusOnlyTapAndBlankCardTapDoNotRestartInputSession() =
        runRobolectricComposeUiTest {
            val keyboard = RecordingKeyboard()
            val coordinator = RaftFocusCoordinator()
            var composerState by mutableStateOf(
                ThreadComposerUiState(
                    instanceId = "conv-voice-edit-aabc7fcf",
                    seedText = "dictated reply text",
                ),
            )
            var hostComposeView: View? = null
            var hostGate: RaftWindowPlatformInputGate? = null
            var sessionStarts = 0
            var sessionDisposals = 0
            var blurCount = 0

            val countingInterceptor =
                object : PlatformTextInputInterceptor {
                    override suspend fun interceptStartInputMethod(
                        request: PlatformTextInputMethodRequest,
                        nextHandler: PlatformTextInputSession,
                    ): Nothing {
                        sessionStarts += 1
                        try {
                            nextHandler.startInputMethod(request)
                        } finally {
                            sessionDisposals += 1
                        }
                    }
                }

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                RaftTheme(appearance = RaftAppearance.Light) {
                    val portal = remember { ThreadComposerSuggestionPortalState() }
                    CompositionLocalProvider(
                        LocalSoftwareKeyboardController provides keyboard,
                        LocalThreadComposerSuggestionPortal provides portal,
                    ) {
                        RaftWindowFocusScope(coordinator = coordinator) {
                            val gate = LocalRaftWindowPlatformInputGate.current
                            SideEffect { hostGate = gate }
                            Column(Modifier.fillMaxSize()) {
                                Box(Modifier.size(1.dp).focusable())
                                RaftFocusRegionHost(RaftFocusRegion.Conversation) {
                                    val focusOnOpen =
                                        rememberComposerFocusOnOpen(
                                            policy = false,
                                            shown = true,
                                            yieldsToSideThread = false,
                                            opensOnMessage = true,
                                        )
                                    InterceptPlatformTextInput(interceptor = countingInterceptor) {
                                        ThreadComposerContent(
                                            surface = ThreadComposerSurface(channelId = "c-voice-edit"),
                                            state = composerState,
                                            onEvent = { action, _, _, _ ->
                                                if (action == "blur") blurCount += 1
                                            },
                                            onKeyboardHeightChange = {},
                                            contentPaddingTop = 0.dp,
                                            contentPaddingBottom = 0.dp,
                                            attachmentPreviewEnabled = false,
                                            autofocusOnOpen = focusOnOpen,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            val gate = checkNotNull(hostGate)
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()

            // 1. FocusOnly (same focusWithoutKeyboard path as voice dictation on unfocused composer).
            runOnIdle {
                composerState =
                    composerState.copy(
                        focusRequestNonce = composerState.focusRequestNonce + 1,
                        focusRequestMeta =
                            ThreadComposerFocusRequestMeta(
                                source = RaftFocusRequestSource.User("voice_dictation"),
                                keyboardMode = ThreadComposerFocusRequestKeyboardMode.FocusOnly,
                            ),
                    )
            }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()
            assertTrue(coordinator.anyComposerFocused)
            assertFalse(composeRoot.onCheckIsTextEditor())
            assertFalse(gate.hasActiveHostSession)
            assertEquals(0, sessionStarts)

            // 2. First direct tap on composer BasicTextField starts the live input session.
            onNode(hasSetTextAction()).performTouchInput { click() }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            assertTrue(gate.hasActiveHostSession)
            assertTrue(composeRoot.onCheckIsTextEditor())

            // 3. Second direct tap on BasicTextField (cursor reposition mid-edit) keeps the same session.
            val shownBeforeSecondTap = keyboard.shown
            mainClock.advanceTimeBy(600L)
            onNode(hasSetTextAction()).performTouchInput { click() }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()
            assertEquals(shownBeforeSecondTap + 1, keyboard.shown)
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            assertEquals(0, blurCount)

            // 4. Tapping the composer card blank padding area hits ThreadComposerPage's .clickable
            //    -> composerKeyboardIntent.focusWithKeyboard(hasActiveSession = hasActiveInputSession)
            //    and must keep the exact same live session running.
            val shownBeforeCardTap = keyboard.shown
            mainClock.advanceTimeBy(600L)
            onNodeWithTag(ThreadComposerCardTestTag).performTouchInput { click(Offset(2f, 2f)) }
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()
            assertEquals(shownBeforeCardTap + 1, keyboard.shown)
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            assertEquals(0, blurCount)
            assertTrue(gate.hasActiveHostSession)
            assertTrue(composeRoot.onCheckIsTextEditor())
        }

    private fun dispatchWindowFocus(composeRoot: View, hasFocus: Boolean) {
        val viewRoot = checkNotNull(composeRoot.rootView.parent) { "composeRoot must be attached to a ViewRootImpl" }
        Shadow.extract<ShadowViewRootImpl>(viewRoot).callWindowFocusChanged(hasFocus)
    }

    private companion object {
        const val MESSAGE_LIST = "message_list"
        const val COMPOSER = "composer"
        const val MENU = "menu"
        const val AUTOFOCUS_FIELD = "autofocus_field"
        const val DIALOG_FIELD = "dialog_field"
    }
}
