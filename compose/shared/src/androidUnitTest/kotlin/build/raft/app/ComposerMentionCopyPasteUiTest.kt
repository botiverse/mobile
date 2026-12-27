package build.raft.app

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.nativeClipboardManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftComposerSendKey
import build.raft.app.data.ThreadSendMessageMention
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * End-to-end Robolectric Compose UI tests for `#proj-mobile:#770`:
 * under `mention_nicknames_v0`, selecting and copying/cutting mentions whose nickname differs from
 * `@handle` (including nicknames with spaces and namesake disambiguation) must put raw `@handle`
 * text onto the system clipboard rather than `OutputTransformation`'s rendered visual text, while
 * preserving `AndroidClipboard` identity for Android's selection toolbar (`ClipboardPasteState`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
@OptIn(ExperimentalTestApi::class)
class ComposerMentionCopyPasteUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val bystander = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-r173", "innout-r173")
    private val linDesign = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-lin-d", "lin-design")
    private val linOps = ThreadSendMessageMention(ComposerStructuredMentionAgentType, "a-lin-o", "lin-ops")

    private fun mentionNicknamesConfig(selected: List<ThreadSendMessageMention>): ThreadComposerMentionNicknamesConfig {
        val candidates =
            listOf(
                ComposerMentionCandidate(bystander.type, bystander.id, bystander.name, "QA Bystander r173"),
                ComposerMentionCandidate(linDesign.type, linDesign.id, linDesign.name, "小林"),
                ComposerMentionCandidate(linOps.type, linOps.id, linOps.name, "小林"),
            )
        val namesakes =
            listOf(
                MentionNamesakeCandidate(bystander.type, bystander.id, bystander.name, "QA Bystander r173"),
                MentionNamesakeCandidate(linDesign.type, linDesign.id, linDesign.name, "小林"),
                MentionNamesakeCandidate(linOps.type, linOps.id, linOps.name, "小林"),
            )
        return ThreadComposerMentionNicknamesConfig(
            units = buildComposerMentionUnits(selected, candidates, namesakes),
            allHandles = candidates.mapTo(LinkedHashSet()) { it.name },
            owners = composerHandleOwners(candidates, emptyList()),
            candidates = candidates,
            rosterPending = false,
        )
    }

    private fun systemClipboardText(): String? {
        val cm = RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
    }

    private fun ComposeUiTest.mountComposer(
        initialText: String,
        config: ThreadComposerMentionNicknamesConfig?,
    ): ThreadComposerEditorOwner {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val owner = ThreadComposerEditorOwner(seedText = initialText, seedAsTask = false)
        setContent {
            val portal = remember { ThreadComposerSuggestionPortalState() }
            val surface = remember { ThreadComposerSurface(channelId = "chan-mention-copy") }
            Box(Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalThreadComposerSuggestionPortal provides portal) {
                    ThreadComposerContentLeaf(
                        surface = surface,
                        state =
                            ThreadComposerUiState(
                                instanceId = "mention-copy-ui-test",
                                seedText = initialText,
                                structuredMentions =
                                    config?.units?.values?.map {
                                        ThreadSendMessageMention(it.type, it.id, it.name)
                                    }.orEmpty(),
                                structuredMentionNames = config?.units?.keys?.toList().orEmpty(),
                                mentionNicknamesConfig = config,
                            ),
                        editorOwner = owner,
                        onEvent = { _, _, _, _ -> },
                        onKeyboardHeightChange = {},
                        contentPaddingTop = 0.dp,
                        contentPaddingBottom = 0.dp,
                        composerSendKeyEnabled = false,
                        composerSendKey = RaftComposerSendKey.Enter,
                        hardwareKeyboardConnected = false,
                        attachmentPreviewEnabled = false,
                    )
                }
            }
        }
        waitForIdle()
        return owner
    }

    @SuppressLint("VisibleForTests")
    @Test
    fun wrappedClipboardPreservesAndroidClipboardIdentityForClipboardPasteState() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            var platformClipboard: Clipboard? = null
            var wrappedClipboard: Clipboard? = null
            setContent {
                val base = LocalClipboard.current
                val tracker = remember { ComposerRawCopySelectionTracker() }
                platformClipboard = base
                wrappedClipboard =
                    rememberComposerMentionCopyClipboard(
                        delegate = base,
                        rawCopyTracker = tracker,
                        isSelectionCollapsed = { true },
                    )
            }
            waitForIdle()
            val base = requireNotNull(platformClipboard)
            val wrapped = requireNotNull(wrappedClipboard)
            assertTrue(wrapped is AndroidClipboard, "Android wrapper must implement AndroidClipboard so ClipboardPasteState never throws")
            assertSame(base.nativeClipboardManager, wrapped.nativeClipboardManager)
        }

    @Test
    fun copyAndCutFullMentionWritesRawHandleToClipboardAndPasteRestoresIt() =
        runRobolectricComposeUiTest {
            val initial = "hi @innout-r173 ok"
            val owner = mountComposer(initialText = initial, config = mentionNicknamesConfig(listOf(bystander)))
            val editor = onNode(hasSetTextAction())
            editor.performClick()
            waitForIdle()

            // Select the full mention `@innout-r173` (rendered visually as `@QA Bystander r173`).
            owner.textFieldState.edit { selection = TextRange(3, 15) }
            waitForIdle()

            // Copy must write raw `@innout-r173`, NOT `@QA Bystander r173`.
            editor.performSemanticsAction(SemanticsActions.CopyText)
            waitForIdle()
            assertEquals("@innout-r173", systemClipboardText())
            assertEquals(initial, owner.text)

            // Re-select and Cut: removes `@innout-r173` from backing text and puts `@innout-r173` on clipboard.
            owner.textFieldState.edit { selection = TextRange(3, 15) }
            waitForIdle()
            editor.performSemanticsAction(SemanticsActions.CutText)
            waitForIdle()
            assertEquals("hi  ok", owner.text)
            assertEquals("@innout-r173", systemClipboardText())

            // Paste back at caret 3 restores exact raw `@innout-r173`.
            editor.performSemanticsAction(SemanticsActions.PasteText)
            waitForIdle()
            assertEquals(initial, owner.text)
        }

    @Test
    fun copyAndCutMultiMentionWithProseAndNamesakeWritesRawHandles() =
        runRobolectricComposeUiTest {
            val initial = "hi @innout-r173 and @lin-design ok"
            val owner =
                mountComposer(
                    initialText = initial,
                    config = mentionNicknamesConfig(listOf(bystander, linDesign)),
                )
            val editor = onNode(hasSetTextAction())
            editor.performClick()
            waitForIdle()

            // Select entire message containing two transformed mentions + surrounding prose.
            owner.textFieldState.edit { selection = TextRange(0, initial.length) }
            waitForIdle()
            editor.performSemanticsAction(SemanticsActions.CopyText)
            waitForIdle()
            assertEquals(initial, systemClipboardText())

            // Plain text outside mentions copies cleanly without corruption.
            owner.textFieldState.edit { selection = TextRange(0, 3) }
            waitForIdle()
            editor.performSemanticsAction(SemanticsActions.CopyText)
            waitForIdle()
            assertEquals("hi ", systemClipboardText())

            // Partial selection wholly inside a mention collapses under default Start/Start wedge
            // affinity (so CopyText may not be offered) and never throws out-of-bounds; if offered,
            // it copies raw `@innout-r173`.
            owner.textFieldState.edit { selection = TextRange(5, 10) }
            waitForIdle()
            if (editor.fetchSemanticsNode().config.getOrNull(SemanticsActions.CopyText) != null) {
                editor.performSemanticsAction(SemanticsActions.CopyText)
                waitForIdle()
                assertEquals("@innout-r173", systemClipboardText())
            }

            // Selection spanning `@innout-r173` and straddling into `@lin-design` resolves raw
            // handles cleanly regardless of whether Compose's wedge affinity includes or excludes
            // the straddled mention.
            owner.textFieldState.edit { selection = TextRange(0, 25) }
            waitForIdle()
            editor.performSemanticsAction(SemanticsActions.CopyText)
            waitForIdle()
            val straddledCopied = systemClipboardText()
            assertTrue(
                straddledCopied == "hi @innout-r173 and " || straddledCopied == "hi @innout-r173 and @lin-design",
                "Expected raw handle text for straddled selection, got: $straddledCopied",
            )

            // Cut whole message puts exact raw text with both `@handle`s on clipboard.
            owner.textFieldState.edit { selection = TextRange(0, initial.length) }
            waitForIdle()
            editor.performSemanticsAction(SemanticsActions.CutText)
            waitForIdle()
            assertEquals("", owner.text)
            assertEquals(initial, systemClipboardText())
        }

    @Test
    fun copyAndCutRemainUnchangedWhenMentionNicknamesFlagIsOff() =
        runRobolectricComposeUiTest {
            val initial = "hi @innout-r173 ok"
            val owner = mountComposer(initialText = initial, config = null)
            val editor = onNode(hasSetTextAction())
            editor.performClick()
            waitForIdle()

            owner.textFieldState.edit { selection = TextRange(3, 15) }
            waitForIdle()
            editor.performSemanticsAction(SemanticsActions.CopyText)
            waitForIdle()
            assertEquals("@innout-r173", systemClipboardText())

            owner.textFieldState.edit { selection = TextRange(3, 15) }
            waitForIdle()
            editor.performSemanticsAction(SemanticsActions.CutText)
            waitForIdle()
            assertEquals("hi  ok", owner.text)
            assertEquals("@innout-r173", systemClipboardText())
        }
}
