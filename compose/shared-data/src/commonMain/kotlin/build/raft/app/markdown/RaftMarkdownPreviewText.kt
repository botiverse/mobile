package build.raft.app.markdown

import build.raft.app.RaftCoreInternalApi

import androidx.compose.runtime.Immutable
import build.raft.app.data.extractQuoteReplyPreviewText
import build.raft.app.data.messageNotificationText
import build.raft.app.data.stripQuoteReplyRefsForPreview
import com.tencent.kuiklybase.markdown.model.RaftGFMFlavourDescriptor
import com.tencent.kuiklybase.markdown.utils.EntityConverter
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.MarkdownParser

/**
 * A message body's Markdown read as one line of text, for every surface that shows a message in a
 * line or two (Activity rows, Saved, search hits, banners, local notifications, the widget, quotes).
 *
 * Parity contract: botiverse/slock `packages/shared/src/notificationDisplay.ts`
 * (`notificationPlainText` + `boundNotificationPreview`), which reads Markdown with the parser the
 * web renders messages with. The rules, node for node:
 * - text and inline code keep their text; a code block keeps its code;
 * - emphasis, strong, strikethrough and link syntax drop their markers (a link reads as its text, an
 *   autolink as its URL); raw HTML, link definitions, rules, list/quote/heading markers and task-list
 *   checkboxes are dropped;
 * - an image reads as its alt text, or "Image";
 * - a table reads "Header: value" for each body cell;
 * - mentions, channel and task references, `$math$` and `:shortcodes:` stay as written (the web
 *   preview has no plugins for them);
 * - entities and backslash escapes are decoded;
 * - every run of whitespace, line breaks and block boundaries included, becomes one space;
 * - a quote reply reads as its sender's own words, not the message it quotes (botiverse/slock #16158).
 *
 * It walks the app's own Markdown tree ([RaftGFMFlavourDescriptor], the one messages render with),
 * so `**` inside code or `_` inside a URL are never mistaken for markup, and an unterminated marker
 * stays a single delimiter token the walker can recognise. Truncation ([maxLength]) happens after
 * flattening, so a cut never lands inside syntax.
 *
 * Styled ranges ([RaftMarkdownPreview.spans]) let a row draw bold, italic, struck, code and link runs
 * inline, as the web `InlineMarkdownPreview` does in the Activity list.
 */
@Immutable
data class RaftMarkdownPreview(
    val text: String,
    val spans: List<RaftMarkdownPreviewSpan> = emptyList(),
) {
    companion object {
        val Empty = RaftMarkdownPreview("")
    }
}

@Immutable
data class RaftMarkdownPreviewSpan(val start: Int, val end: Int, val style: RaftMarkdownPreviewStyle)

enum class RaftMarkdownPreviewStyle { Strong, Emphasis, Strikethrough, Code, Link }

/** web `MAX_NOTIFICATION_BODY_LENGTH`: the push and banner preview length. */
const val RaftMarkdownPreviewNotificationLength = 140

/** web `MAX_NOTIFICATION_MARKDOWN_SOURCE_LENGTH`: no preview shows more, so parse no more. */
@RaftCoreInternalApi const val RaftMarkdownPreviewMaxSourceLength = 2_048

/**
 * The one-line plain text of [markdown]; cut to [maxLength] (ending in "…") when given. A quote reply
 * reads as its sender's own words (web `notificationPlainText` runs `extractQuoteReplyPreviewText`,
 * botiverse/slock #16158). [keepQuotes] keeps its quotes instead, without their `> msg=<id>` lines
 * (web `stripQuoteReplyRefsForPreview`): only where the web keeps them, a search hit.
 */
fun markdownToPreviewText(markdown: String, maxLength: Int? = null, keepQuotes: Boolean = false): String =
    markdownToPreview(markdown, maxLength, keepQuotes).text

/** [markdownToPreviewText] with its styled runs. Cached per body, so list rows can call it per frame. */
fun markdownToPreview(markdown: String, maxLength: Int? = null, keepQuotes: Boolean = false): RaftMarkdownPreview {
    if (markdown.isBlank()) return RaftMarkdownPreview.Empty
    val full = RaftMarkdownPreviewCache.get(markdown, keepQuotes)
    return if (maxLength == null) full else full.truncated(maxLength)
}

@RaftCoreInternalApi fun RaftMarkdownPreview.truncated(maxLength: Int): RaftMarkdownPreview {
    if (text.length <= maxLength) return this
    val keep = (maxLength - 1).coerceAtLeast(0)
    return RaftMarkdownPreview(
        text = text.take(keep) + "…",
        spans = spans.mapNotNull { span ->
            if (span.start >= keep) null else span.copy(end = minOf(span.end, keep))
        },
    )
}

private object RaftMarkdownPreviewCache {
    private const val MaxEntries = 512
    private val lock = SynchronizedObject()
    private val replyEntries = LinkedHashMap<String, RaftMarkdownPreview>()
    private val keptQuoteEntries = LinkedHashMap<String, RaftMarkdownPreview>()

    fun get(markdown: String, keepQuotes: Boolean): RaftMarkdownPreview {
        val entries = if (keepQuotes) keptQuoteEntries else replyEntries
        synchronized(lock) {
            entries.remove(markdown)?.let { cached ->
                entries[markdown] = cached
                return cached
            }
        }
        val computed = flattenMarkdownPreview(markdown, keepQuotes)
        synchronized(lock) {
            entries[markdown] = computed
            while (entries.size > MaxEntries) entries.keys.firstOrNull()?.let(entries::remove) ?: break
        }
        return computed
    }
}

@RaftCoreInternalApi fun flattenMarkdownPreview(markdown: String, keepQuotes: Boolean = false): RaftMarkdownPreview {
    // A quote reply reads as its reply (web `extractQuoteReplyPreviewText`); kept quotes lose their
    // `> msg=<id>` lines (web `stripQuoteReplyRefsForPreview`). Both before the source is cut, as
    // web `notificationPlainText` does, so a long quote never cuts its reply off.
    val quoteReplyText = if (keepQuotes) stripQuoteReplyRefsForPreview(markdown) else extractQuoteReplyPreviewText(markdown)
    val source = quoteReplyText.take(RaftMarkdownPreviewMaxSourceLength)
    val root =
        try {
            MarkdownParser(RaftGFMFlavourDescriptor()).buildMarkdownTreeFromString(source)
        } catch (_: Throwable) {
            // web: a source the parser rejects is shown as written.
            return RaftMarkdownPreview(PreviewWriter(source).apply { appendLiteral(source) }.finish().text)
        }
    return PreviewWriter(source).apply { block(root) }.finish()
}

/**
 * True when [this] contains at least one visible character (not whitespace and not a zero-width /
 * Unicode format control character; web `VISIBLE_CHARACTER` in `previewWords.ts`, `slock#19525`).
 */
@RaftCoreInternalApi fun String.hasVisiblePreviewCharacter(): Boolean =
    any { ch -> !ch.isWhitespace() && ch.category != CharCategory.FORMAT }

/**
 * Unformatted one-line plain-text preview for the Agent Profile Now Card (`slock#19515` +
 * `slock#19525` `InlineMarkdownPreview` `unformatted` + `previewWords.ts` `previewHasWords`):
 * - Keeps tag-like text (`<Card>`, `Map<string>`) literally.
 * - Drops blank-alt images (`![](url)` -> nothing, never `"Image"`), horizontal rules, link
 *   definitions, task checkboxes, empty code blocks, and GFM footnotes (`[^1]` + definitions).
 * - Returns null when the result has no visible characters (or if the parser throws), so callers
 *   never render a trailing `#place · ` with no words after it.
 */
@RaftCoreInternalApi fun markdownToUnformattedPreviewTextOrNull(
    markdown: String,
    metadata: Map<String, String> = emptyMap(),
): String? {
    if (markdown.isBlank()) return null
    val cardNormalized = messageNotificationText(markdown, metadata)
    val quoteReplyText = extractQuoteReplyPreviewText(cardNormalized)
    val (withoutFootnoteDefs, definedFootnotes) = stripGfmFootnoteDefinitions(quoteReplyText)
    val source = withoutFootnoteDefs.take(RaftMarkdownPreviewMaxSourceLength)
    val root =
        try {
            MarkdownParser(RaftGFMFlavourDescriptor()).buildMarkdownTreeFromString(source)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            return null
        }
    val definedLinkLabels =
        if (source.contains('[')) {
            linkedSetOf<String>().also { collectMarkdownLinkDefinitionLabels(root, source, it) }
        } else {
            emptySet()
        }
    val text =
        PreviewWriter(
            source = source,
            unformatted = true,
            definedFootnoteLabels = definedFootnotes,
            definedLinkLabels = definedLinkLabels,
        ).apply { block(root) }.finish().text
    return text.takeIf { it.hasVisiblePreviewCharacter() }
}

private fun collectMarkdownLinkDefinitionLabels(
    node: ASTNode,
    source: String,
    out: MutableSet<String>,
) {
    if (node.type == MarkdownElementTypes.LINK_DEFINITION) {
        node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL }
            ?.let { label ->
                normalizeMarkdownLinkLabel(source.substring(label.startOffset, label.endOffset))?.let(out::add)
            }
        return
    }
    node.children.forEach { child -> collectMarkdownLinkDefinitionLabels(child, source, out) }
}

private fun normalizeMarkdownLinkLabel(raw: String): String? {
    if (raw.length < 2 || raw.first() != '[' || raw.last() != ']') return null
    val collapsed = raw.substring(1, raw.length - 1).trim().replace(Regex("\\s+"), " ").lowercase()
    return collapsed.takeIf { it.isNotEmpty() }
}

private val GFM_FOOTNOTE_DEF_PATTERN = Regex("^ {0,3}\\[\\^([^\\]\\s]+)\\]:(.*)$")

private fun stripGfmFootnoteDefinitions(markdown: String): Pair<String, Set<String>> {
    if (!markdown.contains("[^")) return markdown to emptySet()
    val lines = markdown.split('\n')
    val defined = linkedSetOf<String>()
    val kept = ArrayList<String>(lines.size)
    var fenceChar: Char? = null
    var fenceLen = 0
    var inFootnoteDef = false
    var pendingBlankLines = 0
    for (rawLine in lines) {
        val line = rawLine.trimEnd('\r')
        val trimmedStart = line.trimStart(' ')
        val leadingSpaces = line.length - trimmedStart.length
        if (fenceChar != null) {
            kept += line
            if (leadingSpaces <= 3) {
                val ch = fenceChar
                var count = 0
                while (count < trimmedStart.length && trimmedStart[count] == ch) count++
                if (count >= fenceLen && trimmedStart.substring(count).isBlank()) {
                    fenceChar = null
                    fenceLen = 0
                }
            }
            continue
        }
        if (inFootnoteDef) {
            if (line.isBlank()) {
                pendingBlankLines += 1
                continue
            }
            if (line.startsWith("    ") || line.startsWith("\t")) {
                pendingBlankLines = 0
                continue
            }
            inFootnoteDef = false
            repeat(pendingBlankLines) { kept += "" }
            pendingBlankLines = 0
        }
        if (leadingSpaces <= 3 && (trimmedStart.startsWith("```") || trimmedStart.startsWith("~~~"))) {
            val ch = trimmedStart[0]
            var count = 0
            while (count < trimmedStart.length && trimmedStart[count] == ch) count++
            val rest = trimmedStart.substring(count)
            if (ch == '~' || !rest.contains('`')) {
                fenceChar = ch
                fenceLen = count
                kept += line
                continue
            }
        }
        val match = GFM_FOOTNOTE_DEF_PATTERN.matchEntire(line)
        if (match != null) {
            defined += match.groupValues[1].lowercase()
            inFootnoteDef = true
            pendingBlankLines = 0
            continue
        }
        kept += line
    }
    if (defined.isEmpty()) return markdown to emptySet()
    return kept.joinToString("\n") to defined
}

private fun stripInlineFootnoteRefs(text: String, definedLabels: Set<String>): String {
    if (definedLabels.isEmpty() || !text.contains("[^")) return text
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        if (text[i] == '[' && i + 2 < text.length && text[i + 1] == '^') {
            var backslashes = 0
            var j = i - 1
            while (j >= 0 && text[j] == '\\') {
                backslashes++
                j--
            }
            if (backslashes % 2 == 0) {
                val close = text.indexOf(']', startIndex = i + 2)
                if (close > i + 2) {
                    val label = text.substring(i + 2, close)
                    if (label.none { it.isWhitespace() } && label.lowercase() in definedLabels) {
                        i = close + 1
                        continue
                    }
                }
            }
        }
        out.append(text[i])
        i++
    }
    return out.toString()
}

/**
 * Walks the tree and writes collapsed text. Plain text is buffered so entities and escapes split
 * across tokens (`&#35;` lexes as `&`, `#35`, `;`) decode as one run.
 */
private class PreviewWriter(
    private val source: String,
    private val unformatted: Boolean = false,
    private val definedFootnoteLabels: Set<String> = emptySet(),
    private val definedLinkLabels: Set<String> = emptySet(),
) {
    private val out = StringBuilder()
    private val pending = StringBuilder()
    private var pendingSpace = false
    private val spans = mutableListOf<RaftMarkdownPreviewSpan>()

    fun finish(): RaftMarkdownPreview {
        flush()
        return RaftMarkdownPreview(out.toString(), spans.filter { it.end > it.start })
    }

    private fun ASTNode.text(): String = source.substring(startOffset, endOffset)

    fun block(node: ASTNode) {
        when (node.type) {
            MarkdownElementTypes.CODE_FENCE -> {
                node.children.forEach { child ->
                    when (child.type) {
                        MarkdownTokenTypes.CODE_FENCE_CONTENT -> appendLiteral(child.text())
                        MarkdownTokenTypes.EOL -> separate()
                    }
                }
                separate()
            }
            MarkdownElementTypes.CODE_BLOCK -> {
                node.children.forEach { child ->
                    if (child.type == MarkdownTokenTypes.CODE_LINE) appendLiteral(child.text()) else separate()
                }
                separate()
            }
            GFMElementTypes.TABLE -> table(node)
            GFMElementTypes.BLOCK_MATH -> {
                appendLiteral(node.text())
                separate()
            }
            MarkdownElementTypes.HTML_BLOCK -> {
                if (unformatted) {
                    appendLiteral(node.text())
                }
                separate()
            }
            MarkdownElementTypes.LINK_DEFINITION,
            MarkdownTokenTypes.HORIZONTAL_RULE,
            MarkdownTokenTypes.EOL -> separate()
            MarkdownElementTypes.PARAGRAPH,
            MarkdownTokenTypes.ATX_CONTENT,
            MarkdownTokenTypes.SETEXT_CONTENT -> {
                inline(node.children)
                separate()
            }
            // Markers of the container blocks: `#`, `===`, `- `, `1. `, `[x] `, `> `.
            MarkdownTokenTypes.ATX_HEADER,
            MarkdownTokenTypes.SETEXT_1,
            MarkdownTokenTypes.SETEXT_2,
            MarkdownTokenTypes.LIST_BULLET,
            MarkdownTokenTypes.LIST_NUMBER,
            GFMTokenTypes.CHECK_BOX,
            MarkdownTokenTypes.BLOCK_QUOTE,
            MarkdownTokenTypes.WHITE_SPACE -> separate()
            else ->
                if (node.children.isEmpty()) {
                    // A loose token at block level (rare): keep its text.
                    appendText(node.text())
                } else {
                    node.children.forEach(::block)
                    separate()
                }
        }
    }

    private fun table(node: ASTNode) {
        val header = node.children.firstOrNull { it.type == GFMElementTypes.HEADER }
        val headings = header?.cells()?.map { cell -> cellText(cell) }.orEmpty()
        val rows = node.children.filter { it.type == GFMElementTypes.ROW }
        if (unformatted && rows.isEmpty()) {
            headings.forEach { heading ->
                if (heading.text.isNotBlank()) {
                    appendText(heading.text)
                    separate()
                }
            }
            return
        }
        rows.forEach { row ->
            row.cells().forEachIndexed { index, cell ->
                if (unformatted) {
                    val headingText = headings.getOrNull(index)?.text.orEmpty()
                    val bodyText = cellText(cell).text
                    if (headingText.isNotBlank() && bodyText.isNotBlank()) {
                        appendText(headingText)
                        appendText(": ")
                        appendText(bodyText)
                        separate()
                    } else if (bodyText.isNotBlank()) {
                        appendText(bodyText)
                        separate()
                    } else if (headingText.isNotBlank()) {
                        appendText(headingText)
                        separate()
                    }
                } else {
                    appendText(headings.getOrNull(index)?.text.orEmpty())
                    appendText(": ")
                    inline(cell.children)
                    separate()
                }
            }
        }
    }

    private fun ASTNode.cells(): List<ASTNode> = children.filter { it.type == GFMTokenTypes.CELL }

    private fun cellText(cell: ASTNode): RaftMarkdownPreview =
        PreviewWriter(
            source = source,
            unformatted = unformatted,
            definedFootnoteLabels = definedFootnoteLabels,
            definedLinkLabels = definedLinkLabels,
        )
            .apply { inline(cell.children) }
            .finish()

    fun inline(nodes: List<ASTNode>) {
        nodes.forEachIndexed { index, node -> inlineNode(node, nodes, index) }
    }

    private fun inlineNode(node: ASTNode, siblings: List<ASTNode>, index: Int) {
        when (node.type) {
            MarkdownElementTypes.STRONG -> styled(RaftMarkdownPreviewStyle.Strong) { inline(node.withoutDelimiters()) }
            MarkdownElementTypes.EMPH -> styled(RaftMarkdownPreviewStyle.Emphasis) { inline(node.withoutDelimiters()) }
            GFMElementTypes.STRIKETHROUGH ->
                styled(RaftMarkdownPreviewStyle.Strikethrough) { inline(node.withoutDelimiters()) }
            MarkdownElementTypes.CODE_SPAN -> styled(RaftMarkdownPreviewStyle.Code) { appendLiteral(node.codeSpanText()) }
            MarkdownElementTypes.INLINE_LINK,
            MarkdownElementTypes.FULL_REFERENCE_LINK -> {
                val label =
                    node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT }
                        ?: node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL }
                styled(RaftMarkdownPreviewStyle.Link) { label?.let { inline(it.withoutBrackets()) } }
            }
            MarkdownElementTypes.SHORT_REFERENCE_LINK -> {
                val label =
                    node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT }
                        ?: node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL }
                if (unformatted && label != null) {
                    val rawLabel = label.text()
                    val footnoteLabel =
                        if (rawLabel.length >= 4 && rawLabel.startsWith("[^") && rawLabel.endsWith("]")) {
                            rawLabel.substring(2, rawLabel.length - 1).takeIf { inner -> inner.none(Char::isWhitespace) }
                        } else {
                            null
                        }
                    if (footnoteLabel != null && footnoteLabel.lowercase() in definedFootnoteLabels) {
                        return
                    }
                    val normalizedLinkLabel = normalizeMarkdownLinkLabel(rawLabel)
                    if (normalizedLinkLabel == null || normalizedLinkLabel !in definedLinkLabels) {
                        appendText(node.text())
                        return
                    }
                }
                styled(RaftMarkdownPreviewStyle.Link) { label?.let { inline(it.withoutBrackets()) } }
            }
            MarkdownElementTypes.AUTOLINK ->
                styled(RaftMarkdownPreviewStyle.Link) {
                    node.children.filter { it.type == MarkdownTokenTypes.AUTOLINK }.forEach { appendLiteral(it.text()) }
                }
            GFMTokenTypes.GFM_AUTOLINK -> styled(RaftMarkdownPreviewStyle.Link) { appendLiteral(node.text()) }
            MarkdownElementTypes.IMAGE -> {
                val link = node.children.firstOrNull { it.type != MarkdownTokenTypes.EXCLAMATION_MARK }
                val alt = link?.children?.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT }
                val altText =
                    alt?.let {
                        PreviewWriter(
                            source = source,
                            unformatted = unformatted,
                            definedFootnoteLabels = definedFootnoteLabels,
                            definedLinkLabels = definedLinkLabels,
                        )
                            .apply { inline(it.withoutBrackets()) }
                            .finish()
                            .text
                    }
                val resolved = altText?.takeIf { it.isNotBlank() }
                if (resolved != null) {
                    appendText(resolved)
                    separate()
                } else if (!unformatted) {
                    appendText("Image")
                    separate()
                }
            }
            MarkdownTokenTypes.HTML_TAG -> {
                if (unformatted) {
                    appendLiteral(node.text())
                }
            }
            MarkdownTokenTypes.EOL,
            MarkdownTokenTypes.HARD_LINE_BREAK -> separate()
            // Quote markers of a paragraph's continuation lines.
            MarkdownTokenTypes.BLOCK_QUOTE -> separate()
            // A delimiter no span claimed. A dangling opener (`**foo` from a cut preview) is syntax,
            // not prose; a lone `*` between spaces (`2 * 3`) or inside a word stays.
            MarkdownTokenTypes.EMPH,
            GFMTokenTypes.TILDE,
            MarkdownTokenTypes.BACKTICK ->
                if (!isDanglingOpener(siblings, index)) appendText(node.text())
            else ->
                if (node.children.isEmpty()) appendText(node.text()) else inline(node.children)
        }
    }

    /**
     * True for a run of unclaimed delimiters at the start of a word (start of text or after
     * whitespace, followed by text): an opener whose closer is missing.
     */
    private fun isDanglingOpener(siblings: List<ASTNode>, index: Int): Boolean {
        val type = siblings[index].type
        var first = index
        while (first > 0 && siblings[first - 1].type == type) first--
        var last = index
        while (last < siblings.lastIndex && siblings[last + 1].type == type) last++
        val before = siblings[first].startOffset.let { if (it == 0) null else source[it - 1] }
        val after = siblings[last].endOffset.let { if (it >= source.length) null else source[it] }
        return (before == null || before.isWhitespace()) && after != null && !after.isWhitespace()
    }

    private fun ASTNode.withoutDelimiters(): List<ASTNode> {
        val delimiter: (IElementType) -> Boolean = { it == MarkdownTokenTypes.EMPH || it == GFMTokenTypes.TILDE }
        var from = 0
        var to = children.size
        while (from < to && delimiter(children[from].type) && children[from].children.isEmpty()) from++
        while (to > from && delimiter(children[to - 1].type) && children[to - 1].children.isEmpty()) to--
        return children.subList(from, to)
    }

    private fun ASTNode.withoutBrackets(): List<ASTNode> =
        children.filterNot { it.type == MarkdownTokenTypes.LBRACKET || it.type == MarkdownTokenTypes.RBRACKET }

    /** CommonMark code span content: between the backtick runs, one framing space stripped. */
    private fun ASTNode.codeSpanText(): String {
        val inner = children.dropWhile { it.type == MarkdownTokenTypes.BACKTICK }.dropLastWhile { it.type == MarkdownTokenTypes.BACKTICK }
        if (inner.isEmpty()) return ""
        val text = source.substring(inner.first().startOffset, inner.last().endOffset)
        return if (text.length >= 2 && text.first() == ' ' && text.last() == ' ' && text.isNotBlank()) {
            text.substring(1, text.length - 1)
        } else {
            text
        }
    }

    private inline fun styled(style: RaftMarkdownPreviewStyle, content: () -> Unit) {
        if (unformatted) {
            content()
            return
        }
        flush()
        val start = out.length + if (pendingSpace && out.isNotEmpty()) 1 else 0
        content()
        flush()
        spans += RaftMarkdownPreviewSpan(start, out.length, style)
    }

    /** Prose: entities and escapes decode when the run flushes. */
    fun appendText(text: String) {
        pending.append(text)
    }

    /** Code and URLs: written as is. */
    fun appendLiteral(text: String) {
        flush()
        write(text)
    }

    private fun separate() {
        flush()
        pendingSpace = true
    }

    private fun flush() {
        if (pending.isEmpty()) return
        val raw =
            if (unformatted && definedFootnoteLabels.isNotEmpty()) {
                stripInlineFootnoteRefs(pending.toString(), definedFootnoteLabels)
            } else {
                pending.toString()
            }
        pending.clear()
        if (raw.isEmpty()) return
        val decoded = EntityConverter.replaceEntities(raw, processEntities = true, processEscapes = true)
        write(decoded)
    }

    private fun write(text: String) {
        for (char in text) {
            if (char.isWhitespace()) {
                pendingSpace = true
            } else {
                if (pendingSpace && out.isNotEmpty()) out.append(' ')
                pendingSpace = false
                out.append(char)
            }
        }
    }
}
