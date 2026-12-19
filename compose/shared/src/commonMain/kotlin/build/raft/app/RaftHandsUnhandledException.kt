package build.raft.app

/**
 * What the iOS unhandled-exception hook hands to Hands (`+[Hands recordUnhandledExceptionWithType:
 * message:stackAddresses:]`, iOS SDK 0.3.0) so the crash ticket is named and grouped by the Kotlin
 * exception instead of by SIGABRT in the runtime's terminate frames.
 *
 * Unlike the local diagnostics line ([raftUnhandledExceptionRecord]), the message is uploaded as a
 * ticket field, so it carries no user content: see [raftHandsUnhandledExceptionMessage].
 */

/** How deep [raftUnhandledExceptionRootCause] follows `cause` (also bounds a cause cycle). */
internal const val RaftUnhandledExceptionCauseDepth = 16

/** Hands keeps the first 200 characters of the message; the sanitized one never needs more. */
internal const val RaftHandsUnhandledExceptionMessageMaxChars = 200

/**
 * The innermost cause of [throwable] within [RaftUnhandledExceptionCauseDepth] links (the
 * throwable itself when it has none): where the failure started, which Hands groups on.
 */
internal fun raftUnhandledExceptionRootCause(throwable: Throwable): Throwable =
    generateSequence(throwable) { it.cause }.take(RaftUnhandledExceptionCauseDepth).last()

// `https://…`, `file:///…`, `raft://…`.
private val RaftHandsUrl = Regex("[A-Za-z][A-Za-z0-9+.-]*://\\S*")
private val RaftHandsEmail = Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
// A quoted span, or an opening quote with no closing one (to the end). A single quote only opens
// or closes where no letter or digit touches it, so "doesn't" is not a quote.
private val RaftHandsQuoted =
    Regex(
        "\"[^\"]*(\"|$)|`[^`]*(`|$)|“[^”]*(”|$)|‘[^’]*(’|$)|«[^»]*(»|$)|" +
            "(?<![A-Za-z0-9])'[^']*('(?![A-Za-z0-9])|$)"
    )
// A bracketed value (a collection, a data class or JSON dump), or an unclosed one (to the end).
private val RaftHandsBracketed = Regex("\\{[^{}]*(}|$)|\\[[^\\[\\]]*(]|$)|\\([^()]*(\\)|$)")
private val RaftHandsNumber = Regex("[-+]?[0-9][0-9.,_]*")
private val RaftHandsWhitespace = Regex("\\s+")

/**
 * [message] with user content removed, or null when nothing is left. The rule keeps the fixed
 * words of a library message ("LayoutNode should be attached to an owner", "Index <n> out of
 * bounds for length <n>") and drops every place a value is interpolated:
 *
 * - only the first line (later lines are dumps: JSON input, nested messages);
 * - URLs -> `<url>`, e-mail addresses -> `<email>`, quoted text ("…", '…', `…`, “…”) -> `<q>`,
 *   bracketed values ({…}, […], (…)) -> `<v>`, each to the end of the line when unclosed;
 * - everything from the first `:` or `=` on (the value after a label, `key=value`);
 * - per word: any non-ASCII character -> `<text>` (user text in another script), a `/` or `\` ->
 *   `<path>`, a number -> `<n>`, any other word with a digit -> `<id>` (UUIDs, hex, tokens).
 *
 * What it cannot see: a user value interpolated bare, as plain ASCII letters without quotes,
 * brackets or digits (`"No channel $name"` with an English name). The app's own messages must
 * not do that; library messages do not.
 */
internal fun raftHandsUnhandledExceptionMessage(message: String?): String? {
    val firstLine = message?.lineSequence()?.firstOrNull { it.isNotBlank() } ?: return null
    var text = firstLine
        .replace(RaftHandsUrl, " <url> ")
        .replace(RaftHandsEmail, " <email> ")
        .replace(RaftHandsQuoted, " <q> ")
    // Innermost brackets first, so nested ones collapse into one value.
    while (true) {
        val next = text.replace(RaftHandsBracketed, " <v> ")
        if (next == text) break
        text = next
    }
    val cut = text.indexOfFirst { it == ':' || it == '=' }
    if (cut >= 0) text = text.substring(0, cut)
    val words = text.split(RaftHandsWhitespace).filter { it.isNotEmpty() }.map(::raftHandsMessageWord)
    val result = words.joinToString(" ").trimEnd(',', ';', ' ')
    if (result.isEmpty()) return null
    return if (result.length <= RaftHandsUnhandledExceptionMessageMaxChars) {
        result
    } else {
        result.take(RaftHandsUnhandledExceptionMessageMaxChars - 1) + "…"
    }
}

private val RaftHandsPlaceholders = setOf("<url>", "<email>", "<q>", "<v>", "<text>", "<path>", "<n>", "<id>")

private fun raftHandsMessageWord(word: String): String {
    if (word in RaftHandsPlaceholders) return word
    val core = word.trim { !it.isLetterOrDigit() }
    return when {
        word.any { it.code > 127 } -> "<text>"
        word.any { it == '/' || it == '\\' } -> "<path>"
        core.isNotEmpty() && RaftHandsNumber.matches(core) -> word.replace(core, "<n>")
        word.any { it.isDigit() } -> "<id>"
        else -> word
    }
}
