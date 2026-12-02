package build.raft.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Every text input keeps an open IME composition (iOS marked text, Korean 2-set, Pinyin, Kana)
 * when its owner's value arrives late (tasks #69, #proj-mobile:#519).
 *
 * Owners hand a field their value through `rememberRaftTextFieldState` / `RaftTextFieldSync`
 * (the bridge behind RaftTextField, RaftTextarea, RaftSearchRow and the shared TextField). The
 * bridge never pushes a late or echoed owner value while a composition is open and pushes a
 * genuinely new one once. A field defeats that when it:
 * - builds its own editor (`BasicTextField`, `TextFieldState`) outside the files that already
 *   handle composition themselves (the design-system fields, the thread composer);
 * - keeps a local copy of the value and resets it from the owner (in an effect, or whenever the two
 *   differ while composing), the #519 bug:
 *   `LaunchedEffect(text) { field = TextFieldValue(text, …) }` turns each late echo into a new
 *   value without a composition, and the bridge pushes it, splitting the syllable being typed.
 *
 * Pass the owner's value straight to the field instead; it will tell an echo from a change.
 */
class RaftTextInputImeGuardTest {
    @Test
    fun textInputsGoThroughTheCompositionSafeBridge() {
        val sources = sourceFiles().associateWith { stripComments(it.readText()) }
        assertTrue(sources.size > 100, "sources not found under $SourceRoots")
        val offenders = mutableListOf<String>()
        for ((file, source) in sources) {
            val path = file.invariantSeparatorsPath.substringAfter("compose/")
            if (path !in EditorOwners) {
                OwnEditor.findAll(source).forEach { offenders += "$path:${lineOf(source, it.range.first)} builds its own editor (${it.value.trim()})" }
            }
            effectResyncs(source).forEach { (index, name) ->
                offenders += "$path:${lineOf(source, index)} resets the remembered field value `$name` from an effect"
            }
            CompositionResync.findAll(source).forEach {
                offenders += "$path:${lineOf(source, it.range.first)} resets the field value `${it.groupValues[1]}` while composing"
            }
        }
        if (offenders.isNotEmpty()) {
            fail(
                "A text input can reset an open IME composition (#proj-mobile:#519). Pass the owner's value to " +
                    "RaftTextField / RaftTextarea / rememberRaftTextFieldState and let the bridge reconcile it:\n" +
                    offenders.joinToString("\n")
            )
        }
    }

    @Test
    fun theGuardSeesTheBugItWasWrittenFor() {
        val bug =
            """
            var field by remember { mutableStateOf(TextFieldValue(text)) }
            LaunchedEffect(text) { if (field.text != text) field = TextFieldValue(text, TextRange(text.length)) }
            """.trimIndent()
        assertTrue(effectResyncs(bug).isNotEmpty())
        val multiline =
            """
            val value = remember { mutableStateOf(TextFieldValue()) }
            LaunchedEffect(remote) {
                if (value.value.text != remote) {
                    value.value = TextFieldValue(remote)
                }
            }
            """.trimIndent()
        assertTrue(effectResyncs(multiline).isNotEmpty())
        // A named argument building a send request is no reset.
        val request =
            """
            var value by remember { mutableStateOf("") }
            LaunchedEffect(pending) { send(pending.copy(value = TextFieldValue(draft))) }
            """.trimIndent()
        assertTrue(effectResyncs(request).isEmpty())
        // A one-time fill when the page loads is no resync.
        val prefill =
            """
            var handle by remember { mutableStateOf(TextFieldValue()) }
            LaunchedEffect(Unit) { handle = TextFieldValue(load()) }
            """.trimIndent()
        assertTrue(effectResyncs(prefill).isEmpty())
        // The same copy, reset while composing rather than in an effect (Runtime Form v2's Secret had it).
        assertTrue(CompositionResync.containsMatchIn("if (secret.text != current) secret = TextFieldValue(current)"))
        assertTrue(OwnEditor.containsMatchIn("val s = rememberTextFieldState(initial)"))
        assertTrue(OwnEditor.containsMatchIn("BasicTextField(value = v, onValueChange = {})"))
        assertTrue(!OwnEditor.containsMatchIn("val s = rememberRaftTextFieldState(text, onChange)"))
        assertTrue(effectResyncs("var f by remember { mutableStateOf(1) }\nLaunchedEffect(focus) { if (focus) f = 2 }").isEmpty())
    }

    /**
     * `(index, name)` for each assignment of a new TextFieldValue to state this file remembers
     * (`var x by remember { … }`, `val x = remember { mutableStateOf(…) }`), inside an effect body.
     */
    private fun effectResyncs(source: String): List<Pair<Int, String>> {
        val remembered = RememberedState.findAll(source).map { it.groupValues[1] }.toSet()
        if (remembered.isEmpty()) return emptyList()
        return EffectStart.findAll(source).filter { it.groupValues[1].trim() !in OnceKeys }.flatMap { start ->
            val open = start.range.last
            val close = matchingBrace(source, open)
            val body = source.substring(open, close)
            ResetAssignment.findAll(body)
                .filter { it.groupValues[1] in remembered && !isNamedArgument(body, it.range.first) }
                .map { open + it.range.first to it.groupValues[1] }
        }.toList()
    }

    /** `name = …` right after `(` or `,` is a named argument, not an assignment. */
    private fun isNamedArgument(body: String, index: Int): Boolean {
        var i = index - 1
        while (i >= 0 && body[i].isWhitespace()) i--
        return i >= 0 && (body[i] == '(' || body[i] == ',')
    }

    private fun matchingBrace(source: String, open: Int): Int {
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return source.length
    }

    private fun sourceFiles(): List<File> =
        SourceRoots.map(::repositoryFile)
            .filter { it.isDirectory }
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }

    private fun repositoryFile(relativePath: String): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        return generateSequence(start) { it.parentFile }
            .map { File(it, relativePath) }
            .firstOrNull { it.exists() }
            ?: File(start, relativePath)
    }

    private fun lineOf(source: String, index: Int): Int = source.substring(0, index).count { it == '\n' } + 1

    /** Comments blanked out, line breaks kept so line numbers still match. */
    private fun stripComments(source: String): String =
        CommentPattern.replace(source) { match -> match.value.replace(Regex("[^\n]"), " ") }

    private companion object {
        val SourceRoots =
            listOf(
                "compose/shared/src/commonMain/kotlin",
                "compose/shared/src/iosMain/kotlin",
                "compose/shared/src/nativeMain/kotlin",
                "compose/shared/src/jvmCommonMain/kotlin",
                "compose/shared/src/desktopMain/kotlin",
                "compose/shared/src/androidMain/kotlin",
                "compose/designsystem/src/commonMain/kotlin",
                "compose/ui-cmp/src/commonMain/kotlin",
                "compose/androidApp/src/main/java",
                "compose/desktopApp/src/main/kotlin",
            )

        /**
         * Files that build an editor themselves and handle a composition on their own: the
         * design-system fields and the bridge; the shared TextField; the thread composer, which
         * owns its TextFieldState and holds store commands while a composition is open; an iOS
         * paste probe with no owner value at all.
         */
        val EditorOwners =
            setOf(
                "designsystem/src/commonMain/kotlin/build/raft/designsystem/components/RaftTextField.kt",
                "designsystem/src/commonMain/kotlin/build/raft/designsystem/components/RaftTextFieldState.kt",
                "designsystem/src/commonMain/kotlin/build/raft/designsystem/components/RaftMenu.kt",
                "shared/src/commonMain/kotlin/build/raft/app/BasicWidget.kt",
                "shared/src/commonMain/kotlin/build/raft/app/composer/ThreadComposerPage.kt",
                "shared/src/commonMain/kotlin/build/raft/app/composer/ThreadComposerQuoteModel.kt",
                "shared/src/iosMain/kotlin/build/raft/app/RaftIosComposerPasteProbe.kt",
            )

        /** A BasicTextField, BasicSecureTextField or TextFieldState of its own. */
        val OwnEditor = Regex("""(?<![\w.])(BasicTextField|BasicSecureTextField|TextFieldState|rememberTextFieldState)\s*\(""")

        /** The opening brace of an effect body. */
        val EffectStart = Regex("""\b(?:LaunchedEffect|SideEffect|DisposableEffect)\b(?:\s*\(([^{}]*?)\))?\s*\{""")

        /** An effect on these keys runs once (a first fill, as a sign-in prefill), never on an echo. */
        val OnceKeys = setOf("Unit", "true")

        /** State a composable remembers: a local copy of a value lives in one. */
        val RememberedState = Regex("""\b(?:var|val)\s+(\w+)\s*(?::[^=]+)?(?:by|=)\s*remember\b""")

        /** `if (x.text != owner) x = TextFieldValue(owner…)`: a local copy reset whenever it differs. */
        val CompositionResync = Regex("""\bif\s*\(\s*(\w+)\.text\s*!=\s*[\w.]+\s*\)\s*\{?\s*\1\s*=\s*TextFieldValue\(""")

        /** `x = TextFieldValue(` / `x.value = TextFieldValue(`. */
        val ResetAssignment = Regex("""(?<![\w.])(\w+)(?:\.value)?\s*=\s*TextFieldValue\(""")

        val CommentPattern = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
    }
}
