package build.raft.app

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.RaftHostImeInsets
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftComposerSendKey
import build.raft.app.thread.ComposerQuoteBlocksTestTag
import build.raft.app.thread.LocalThreadQuoteReplyHost
import build.raft.app.thread.ThreadQuoteChipAvatarLookup
import build.raft.app.thread.ThreadQuoteReplyHost
import build.raft.app.thread.composerQuoteChipTestTag
import build.raft.app.thread.composerQuoteInsertBelowTestTag
import build.raft.app.thread.composerQuoteRemoveTestTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

/**
 * End-to-end touch-only Robolectric tests for quote dismissal keyboard & focus handoff
 * (`#wg-mobile-sync:#587`):
 * - Removing the last quote (via `×` or double-Backspace) while the soft keyboard is open waits
 *   until the plain composer mounts, keeps focus + keyboard open, and preserves the user's cursor.
 * - Removing the last quote while the soft keyboard is closed never opens the soft keyboard on a
 *   touch-only host.
 * - Removing one of multiple quotes while the soft keyboard is open keeps the active input session
 *   and preserves the merged cursor position.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
class ThreadComposerQuoteDismissKeyboardUiTest {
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

    private class Harness(
        val host: ThreadQuoteReplyHost,
        val keyboard: RecordingKeyboard,
        val hostIme: RaftHostImeInsets,
        val composeRoot: () -> View,
        val observedHardwareKeyboardConnected: () -> Boolean,
    )

    private fun ComposeUiTest.showTouchComposer(
        initialDraft: String = "",
        initialImeBottomPx: Int = 0,
    ): Harness {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val keyboard = RecordingKeyboard()
        val hostIme = RaftHostImeInsets().apply { imeBottomPx = initialImeBottomPx }
        val host =
            ThreadQuoteReplyHost(
                avatarLookup = ThreadQuoteChipAvatarLookup.Empty,
                onJumpToQuotedMessage = {},
                onQuoteFeedback = {},
            )
        var capturedView: View? = null
        var capturedHardwareKeyboard = true
        setContent {
            val view = LocalView.current
            val hwConnected = rememberRaftHardwareKeyboardConnected()
            SideEffect {
                capturedView = view
                capturedHardwareKeyboard = hwConnected
            }
            val portal = remember { ThreadComposerSuggestionPortalState() }
            RaftDesignSystemTheme {
                CompositionLocalProvider(
                    LocalSoftwareKeyboardController provides keyboard,
                    LocalRaftHostImeInsets provides hostIme,
                    LocalThreadComposerSuggestionPortal provides portal,
                    LocalThreadQuoteReplyHost provides host,
                ) {
                    RaftWindowFocusScope {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                            ThreadComposerContent(
                                surface = ThreadComposerSurface(channelId = "c-quote-kb"),
                                state =
                                    ThreadComposerUiState(
                                        instanceId = "quote-dismiss-kb-test",
                                        seedText = initialDraft,
                                    ),
                                onEvent = { _, _, _, _ -> },
                                onSendRequest = { ThreadComposerSendAdmission.Started },
                                onKeyboardHeightChange = {},
                                contentPaddingTop = 0.dp,
                                contentPaddingBottom = 0.dp,
                                composerSendKeyEnabled = true,
                                composerSendKey = RaftComposerSendKey.Enter,
                                hardwareKeyboardConnected = false,
                                attachmentPreviewEnabled = true,
                            )
                        }
                    }
                }
                ThreadComposerSuggestionPortalHost(portal)
            }
        }
        waitForIdle()
        val root = checkNotNull(capturedView)
        runOnIdle { dispatchWindowFocus(root, true) }
        waitForIdle()
        return Harness(
            host = host,
            keyboard = keyboard,
            hostIme = hostIme,
            composeRoot = { root },
            observedHardwareKeyboardConnected = { capturedHardwareKeyboard },
        )
    }

    private fun dispatchWindowFocus(composeRoot: View, hasFocus: Boolean) {
        val viewRoot = checkNotNull(composeRoot.rootView.parent) { "composeRoot must be attached to a ViewRootImpl" }
        Shadow.extract<ShadowViewRootImpl>(viewRoot).callWindowFocusChanged(hasFocus)
    }

    private fun ComposeUiTest.nodeExists(tag: String): Boolean =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun removingLastQuoteByButtonWithKeyboardOpenKeepsPlainComposerFocusedKeyboardAndCaret() =
        runRobolectricComposeUiTest {
            ThreadComposerQuoteMetaCache.clear()
            try {
                val harness = showTouchComposer(initialImeBottomPx = 600)
                assertFalse(harness.observedHardwareKeyboardConnected(), "test must run as touch-only host")

                harness.host.requestInsertQuote(ThreadComposerQuoteInsert(quote = QuoteA, fallbackMarkdown = ""))
                waitForIdle()
                assertTrue(nodeExists(ComposerQuoteBlocksTestTag))

                val segmentedEditor = onNodeWithTag("composer_textarea", useUnmergedTree = true)
                segmentedEditor.performClick()
                waitForIdle()
                segmentedEditor.performTextInput("hello")
                waitForIdle()
                segmentedEditor.performSemanticsAction(SemanticsActions.SetSelection) { it(2, 2, false) }
                waitForIdle()

                val composeRoot = harness.composeRoot()
                assertTrue(composeRoot.onCheckIsTextEditor(), "segmented editor should hold active input session")
                val shownBefore = harness.keyboard.shown

                onNodeWithTag(composerQuoteRemoveTestTag(0), useUnmergedTree = true).performClick()
                waitForIdle()

                assertFalse(nodeExists(ComposerQuoteBlocksTestTag), "removing last quote returns to plain composer")
                val plainEditor = onNode(hasSetTextAction(), useUnmergedTree = true)
                plainEditor.assertIsFocused()
                assertTrue(
                    harness.keyboard.shown > shownBefore,
                    "plain composer handoff should keep/raise open keyboard (before=$shownBefore, after=${harness.keyboard.shown})",
                )
                assertTrue(
                    composeRoot.onCheckIsTextEditor(),
                    "plain composer must keep an active platform input session when keyboard was open",
                )
                val plainConfig = plainEditor.fetchSemanticsNode().config
                assertEquals("hello", plainConfig.getOrNull(SemanticsProperties.EditableText)?.text)
                assertEquals(TextRange(2), plainConfig.getOrNull(SemanticsProperties.TextSelectionRange))

                plainEditor.performTextInput("X")
                waitForIdle()
                assertEquals(
                    "heXllo",
                    plainEditor.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text,
                )
            } finally {
                ThreadComposerQuoteMetaCache.clear()
            }
        }

    @Test
    fun removingLastQuoteByDoubleBackspaceWithKeyboardOpenKeepsPlainComposerFocusedAndKeyboardOpen() =
        runRobolectricComposeUiTest {
            ThreadComposerQuoteMetaCache.clear()
            try {
                val harness = showTouchComposer(initialImeBottomPx = 600)
                assertFalse(harness.observedHardwareKeyboardConnected(), "test must run as touch-only host")

                harness.host.requestInsertQuote(ThreadComposerQuoteInsert(quote = QuoteA, fallbackMarkdown = ""))
                waitForIdle()

                val segmentedEditor = onNodeWithTag("composer_textarea", useUnmergedTree = true)
                segmentedEditor.performClick()
                waitForIdle()
                segmentedEditor.performTextInput("hello")
                waitForIdle()
                segmentedEditor.performSemanticsAction(SemanticsActions.SetSelection) { it(0, 0, false) }
                waitForIdle()

                val composeRoot = harness.composeRoot()
                assertTrue(composeRoot.onCheckIsTextEditor())
                val shownBefore = harness.keyboard.shown

                // First Backspace arms the quote; second removes it and returns to plain composer.
                segmentedEditor.performKeyInput { pressKey(Key.Backspace) }
                waitForIdle()
                assertTrue(nodeExists(composerQuoteChipTestTag(0)))
                segmentedEditor.performKeyInput { pressKey(Key.Backspace) }
                waitForIdle()

                assertFalse(nodeExists(ComposerQuoteBlocksTestTag), "double-Backspace should exit segmented mode")
                val plainEditor = onNode(hasSetTextAction(), useUnmergedTree = true)
                plainEditor.assertIsFocused()
                assertTrue(harness.keyboard.shown > shownBefore)
                assertTrue(composeRoot.onCheckIsTextEditor())
                val plainConfig = plainEditor.fetchSemanticsNode().config
                assertEquals("hello", plainConfig.getOrNull(SemanticsProperties.EditableText)?.text)
                assertEquals(TextRange(0), plainConfig.getOrNull(SemanticsProperties.TextSelectionRange))

                plainEditor.performTextInput("X")
                waitForIdle()
                assertEquals(
                    "Xhello",
                    plainEditor.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text,
                )
            } finally {
                ThreadComposerQuoteMetaCache.clear()
            }
        }

    @Test
    fun removingLastQuoteWithKeyboardClosedDoesNotOpenSoftKeyboard() =
        runRobolectricComposeUiTest {
            ThreadComposerQuoteMetaCache.clear()
            try {
                ThreadComposerQuoteMetaCache.remember(QuoteA)
                val harness =
                    showTouchComposer(
                        initialDraft = "> ${QuoteA.excerpt}\n> msg=11111111\n\nhello",
                        initialImeBottomPx = 0,
                    )
                assertFalse(harness.observedHardwareKeyboardConnected(), "test must run as touch-only host")
                assertTrue(nodeExists(ComposerQuoteBlocksTestTag))

                val composeRoot = harness.composeRoot()
                assertEquals(0, harness.keyboard.shown)
                assertFalse(composeRoot.onCheckIsTextEditor(), "keyboard should start closed")

                onNodeWithTag(composerQuoteRemoveTestTag(0), useUnmergedTree = true).performClick()
                waitForIdle()

                assertFalse(nodeExists(ComposerQuoteBlocksTestTag))
                val plainEditor = onNode(hasSetTextAction(), useUnmergedTree = true)
                plainEditor.assertIsFocused()
                assertEquals(0, harness.keyboard.shown, "removing quote with keyboard closed must not call show()")
                assertFalse(
                    composeRoot.onCheckIsTextEditor(),
                    "removing quote with keyboard closed must not start a soft-keyboard input session",
                )
                assertEquals(
                    "hello",
                    plainEditor.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text,
                )

                // Direct tap afterwards must still wake the platform input session normally.
                plainEditor.performTouchInput { click() }
                waitForIdle()
                assertTrue(
                    composeRoot.onCheckIsTextEditor(),
                    "tapping the plain composer after closed-keyboard quote removal should still open the keyboard",
                )
            } finally {
                ThreadComposerQuoteMetaCache.clear()
            }
        }

    @Test
    fun removingOneOfMultipleQuotesWithKeyboardOpenKeepsKeyboardAndPreservesMergedCaret() =
        runRobolectricComposeUiTest {
            ThreadComposerQuoteMetaCache.clear()
            try {
                val harness = showTouchComposer(initialImeBottomPx = 600)
                assertFalse(harness.observedHardwareKeyboardConnected(), "test must run as touch-only host")

                harness.host.requestInsertQuote(ThreadComposerQuoteInsert(quote = QuoteA, fallbackMarkdown = ""))
                waitForIdle()
                harness.host.requestInsertQuote(ThreadComposerQuoteInsert(quote = QuoteB, fallbackMarkdown = ""))
                waitForIdle()

                onNodeWithTag(composerQuoteInsertBelowTestTag(0), useUnmergedTree = true).performClick()
                waitForIdle()
                onNodeWithTag("composer_textarea", useUnmergedTree = true).performTextInput("First")
                waitForIdle()

                onNodeWithTag(composerTextBlockTestTag(3, isPrimary = false), useUnmergedTree = true).performClick()
                waitForIdle()
                val trailingEditor = onNodeWithTag("composer_textarea", useUnmergedTree = true)
                trailingEditor.performTextInput("Second")
                waitForIdle()
                trailingEditor.performSemanticsAction(SemanticsActions.SetSelection) { it(3, 3, false) }
                waitForIdle()

                val composeRoot = harness.composeRoot()
                assertTrue(composeRoot.onCheckIsTextEditor())
                val shownBefore = harness.keyboard.shown

                onNodeWithTag(composerQuoteRemoveTestTag(1), useUnmergedTree = true).performClick()
                waitForIdle()

                assertTrue(nodeExists(ComposerQuoteBlocksTestTag), "one quote remains segmented")
                assertTrue(nodeExists(composerQuoteChipTestTag(0)))
                assertFalse(nodeExists(composerQuoteChipTestTag(1)))
                val survivingEditor = onNodeWithTag("composer_textarea", useUnmergedTree = true)
                survivingEditor.assertIsFocused()
                assertTrue(harness.keyboard.shown > shownBefore)
                assertTrue(composeRoot.onCheckIsTextEditor())
                val config = survivingEditor.fetchSemanticsNode().config
                assertEquals("First\nSecond", config.getOrNull(SemanticsProperties.EditableText)?.text)
                assertEquals(TextRange("First\nSec".length), config.getOrNull(SemanticsProperties.TextSelectionRange))

                survivingEditor.performTextInput("!")
                waitForIdle()
                assertEquals(
                    "First\nSec!ond",
                    survivingEditor.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text,
                )
            } finally {
                ThreadComposerQuoteMetaCache.clear()
            }
        }

    @Test
    fun removingLastQuoteByDoubleBackspaceBetweenSurroundingTextPlacesCaretAtMergeSeam() =
        runRobolectricComposeUiTest {
            ThreadComposerQuoteMetaCache.clear()
            try {
                ThreadComposerQuoteMetaCache.remember(QuoteA)
                val harness =
                    showTouchComposer(
                        initialDraft = "Before\n\n> ${QuoteA.excerpt}\n> msg=11111111\n\nAfter",
                        initialImeBottomPx = 600,
                    )
                assertFalse(harness.observedHardwareKeyboardConnected(), "test must run as touch-only host")

                val trailingEditor = onNodeWithTag("composer_textarea", useUnmergedTree = true)
                trailingEditor.performClick()
                waitForIdle()
                trailingEditor.performSemanticsAction(SemanticsActions.SetSelection) { it(0, 0, false) }
                waitForIdle()

                val composeRoot = harness.composeRoot()
                assertTrue(composeRoot.onCheckIsTextEditor())
                val shownBefore = harness.keyboard.shown

                trailingEditor.performKeyInput { pressKey(Key.Backspace) }
                waitForIdle()
                trailingEditor.performKeyInput { pressKey(Key.Backspace) }
                waitForIdle()

                assertFalse(nodeExists(ComposerQuoteBlocksTestTag))
                val plainEditor = onNode(hasSetTextAction(), useUnmergedTree = true)
                plainEditor.assertIsFocused()
                assertTrue(harness.keyboard.shown > shownBefore)
                assertTrue(composeRoot.onCheckIsTextEditor())
                val config = plainEditor.fetchSemanticsNode().config
                assertEquals("Before\nAfter", config.getOrNull(SemanticsProperties.EditableText)?.text)
                assertEquals(TextRange("Before".length), config.getOrNull(SemanticsProperties.TextSelectionRange))
            } finally {
                ThreadComposerQuoteMetaCache.clear()
            }
        }

    @Test
    fun removingLastQuoteImmediatelyAfterKeyboardClosesDoesNotReopenSoftKeyboard() =
        runRobolectricComposeUiTest {
            ThreadComposerQuoteMetaCache.clear()
            try {
                val harness = showTouchComposer(initialImeBottomPx = 600)
                assertFalse(harness.observedHardwareKeyboardConnected(), "test must run as touch-only host")

                harness.host.requestInsertQuote(ThreadComposerQuoteInsert(quote = QuoteA, fallbackMarkdown = ""))
                waitForIdle()
                val segmentedEditor = onNodeWithTag("composer_textarea", useUnmergedTree = true)
                segmentedEditor.performClick()
                waitForIdle()
                segmentedEditor.performTextInput("hello")
                waitForIdle()

                // Close the soft keyboard synchronously without waiting for any async inset callback.
                runOnIdle { harness.hostIme.imeBottomPx = 0 }
                val shownAfterClose = harness.keyboard.shown

                onNodeWithTag(composerQuoteRemoveTestTag(0), useUnmergedTree = true).performClick()
                waitForIdle()

                assertFalse(nodeExists(ComposerQuoteBlocksTestTag))
                val plainEditor = onNode(hasSetTextAction(), useUnmergedTree = true)
                plainEditor.assertIsFocused()
                assertEquals(
                    shownAfterClose,
                    harness.keyboard.shown,
                    "closing the keyboard right before removing the quote must not call show()",
                )
                assertFalse(
                    harness.composeRoot().onCheckIsTextEditor(),
                    "closing the keyboard right before removing the quote must not start a soft-keyboard session",
                )
            } finally {
                ThreadComposerQuoteMetaCache.clear()
            }
        }

    @Test
    fun removingMiddleQuoteAfterClosedDismissAndDirectTapKeepsMergedBlockInputSessionActive() =
        runRobolectricComposeUiTest {
            ThreadComposerQuoteMetaCache.clear()
            try {
                ThreadComposerQuoteMetaCache.remember(QuoteA)
                ThreadComposerQuoteMetaCache.remember(QuoteB)
                ThreadComposerQuoteMetaCache.remember(QuoteC)
                val harness =
                    showTouchComposer(
                        initialDraft =
                            "> ${QuoteA.excerpt}\n> msg=11111111\n\nFirst\n\n" +
                                "> ${QuoteB.excerpt}\n> msg=22222222\n\nSecond\n\n" +
                                "> ${QuoteC.excerpt}\n> msg=33333333\n\nThird",
                        initialImeBottomPx = 0,
                    )
                assertFalse(harness.observedHardwareKeyboardConnected(), "test must run as touch-only host")

                // 1. Remove QuoteC while keyboard is closed -> focuses the merged block without raising keyboard.
                onNodeWithTag(composerQuoteRemoveTestTag(2), useUnmergedTree = true).performClick()
                waitForIdle()
                val composeRoot = harness.composeRoot()
                assertEquals(0, harness.keyboard.shown)
                assertFalse(composeRoot.onCheckIsTextEditor())

                // 2. User taps directly on the trailing block ("Second\nThird") to open the soft keyboard.
                val trailingEditor = onNodeWithTag("composer_textarea", useUnmergedTree = true)
                trailingEditor.performTouchInput { click() }
                runOnIdle { harness.hostIme.imeBottomPx = 600 }
                waitForIdle()
                assertTrue(composeRoot.onCheckIsTextEditor(), "direct tap must open platform input session")
                trailingEditor.performSemanticsAction(SemanticsActions.SetSelection) { it(3, 3, false) }
                waitForIdle()
                val shownBefore = harness.keyboard.shown

                // 3. Remove QuoteB (2 -> 1), merging trailing block into First; per-block keyboardIntent
                //    must keep First's showKeyboardOnFocus = true with zero dispose-order race.
                onNodeWithTag(composerQuoteRemoveTestTag(1), useUnmergedTree = true).performClick()
                waitForIdle()

                val survivingEditor = onNodeWithTag("composer_textarea", useUnmergedTree = true)
                survivingEditor.assertIsFocused()
                assertTrue(harness.keyboard.shown > shownBefore)
                assertTrue(
                    composeRoot.onCheckIsTextEditor(),
                    "surviving block must establish an active input session after prior closed-keyboard dismiss",
                )
                val config = survivingEditor.fetchSemanticsNode().config
                assertEquals("First\nSecond\nThird", config.getOrNull(SemanticsProperties.EditableText)?.text)
                assertEquals(TextRange("First\nSec".length), config.getOrNull(SemanticsProperties.TextSelectionRange))
            } finally {
                ThreadComposerQuoteMetaCache.clear()
            }
        }

    private companion object {
        val QuoteA =
            PendingComposerQuote(
                messageId = "11111111-1111-4111-8111-111111111111",
                authorName = "Alice",
                authorType = "user",
                excerpt = "first question",
                isPartial = true,
            )
        val QuoteB =
            PendingComposerQuote(
                messageId = "22222222-2222-4222-8222-222222222222",
                authorName = "Sage",
                authorType = "agent",
                excerpt = "second question",
                isPartial = false,
            )
        val QuoteC =
            PendingComposerQuote(
                messageId = "33333333-3333-4333-8333-333333333333",
                authorName = "Nova",
                authorType = "user",
                excerpt = "third question",
                isPartial = true,
            )
    }
}
