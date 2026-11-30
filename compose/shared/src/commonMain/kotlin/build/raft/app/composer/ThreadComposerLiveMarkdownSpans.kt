package build.raft.app

import com.tencent.kuiklybase.markdown.model.RaftGFMFlavourDescriptor
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.MarkdownParser

/** UTF-16 half-open offset range `[from, to)` into the untouched composer Markdown source. */
internal data class LiveMarkdownSourceRange(
    val from: Int,
    val to: Int,
) {
    val length: Int get() = (to - from).coerceAtLeast(0)
    val isEmpty: Boolean get() = to <= from
}

internal enum class LiveMarkdownInlineStyle {
    Strong,
    Emphasis,
    Delete,
    InlineCode,
    Link,
}

/**
 * Formatted span extracted from the message Markdown parser's AST (port of web
 * `packages/web/src/features/composer/liveMarkdownSpans.ts`, `#wg-mobile-sync:#371`,
 * `botiverse/slock#17243`).
 *
 * Only spans whose exact surrounding Markdown syntax matches the AST node are emitted; anything
 * the editor cannot represent 1:1 (tables, math, setext headings, task boxes, autolinks, bare URLs,
 * images, reference links, raw HTML, indented code blocks, quotes containing code fences) stays
 * plain source ("under-render rather than render wrong").
 */
internal sealed interface LiveMarkdownSpan {
    val from: Int
    val to: Int

    /** Bold, italic, strikethrough, inline code, or safe inline link: marks reveal under caret. */
    data class Inline(
        val style: LiveMarkdownInlineStyle,
        override val from: Int,
        override val to: Int,
        val marks: List<LiveMarkdownSourceRange>,
    ) : LiveMarkdownSpan

    /** ATX heading `#`..`######`: `# ` mark reveals while caret is on the line. */
    data class Heading(
        val depth: Int,
        override val from: Int,
        override val to: Int,
        val mark: LiveMarkdownSourceRange,
    ) : LiveMarkdownSpan

    /** One line of a block quote: leading `>` marks reveal while caret is on the line. */
    data class QuoteLine(
        override val from: Int,
        override val to: Int,
        val mark: LiveMarkdownSourceRange,
    ) : LiveMarkdownSpan

    /** Unordered (`-`/`*`/`+`) or ordered (`1.`/`1)`) list marker, rendered as bullet or number. */
    data class ListMarker(
        val ordered: Boolean,
        val number: Int,
        override val from: Int,
        override val to: Int,
        val mark: LiveMarkdownSourceRange,
    ) : LiveMarkdownSpan

    /** Fenced code block (` ``` ` or `~~~`): monospace block with dimmed fence lines. */
    data class CodeBlock(
        override val from: Int,
        override val to: Int,
        val fences: List<LiveMarkdownSourceRange>,
    ) : LiveMarkdownSpan
}

private val LiveMarkdownFlavour = RaftGFMFlavourDescriptor()
private val LiveMarkdownParser = MarkdownParser(LiveMarkdownFlavour)

/** Parses [source] with the exact same [RaftGFMFlavourDescriptor] parser that renders sent messages. */
internal fun parseComposerMessageMarkdownTree(source: String): ASTNode =
    LiveMarkdownParser.buildMarkdownTreeFromString(source)

/**
 * Extracts live-preview spans for [source] in source order (`from` ascending, outer spans before
 * inner spans).
 */
internal fun threadComposerLiveMarkdownSpans(
    source: String,
    tree: ASTNode = parseComposerMessageMarkdownTree(source),
): List<LiveMarkdownSpan> {
    if (source.isEmpty()) return emptyList()
    val spans = mutableListOf<LiveMarkdownSpan>()
    visitLiveMarkdownNode(
        source = source,
        node = tree,
        listContext = null,
        inQuote = false,
        listItemIndex = 0,
        spans = spans,
    )
    return spans.sortedWith(compareBy<LiveMarkdownSpan> { it.from }.thenByDescending { it.to })
}

/**
 * Extracts inline live-preview spans from the children of [parent] (e.g. a GFM table cell whose
 * parent table is skipped by [threadComposerLiveMarkdownSpans] for drawing, but whose inline spans
 * still participate in format toggling, botiverse/slock #17609).
 */
internal fun collectComposerLiveMarkdownChildSpans(
    source: String,
    parent: ASTNode,
    spans: MutableList<LiveMarkdownSpan>,
) {
    parent.children.forEach { child ->
        visitLiveMarkdownNode(
            source = source,
            node = child,
            listContext = null,
            inQuote = false,
            listItemIndex = 0,
            spans = spans,
        )
    }
}

private fun visitLiveMarkdownNode(
    source: String,
    node: ASTNode,
    listContext: ListContext?,
    inQuote: Boolean,
    listItemIndex: Int,
    spans: MutableList<LiveMarkdownSpan>,
) {
    val from = node.startOffset.coerceIn(0, source.length)
    val to = node.endOffset.coerceIn(from, source.length)
    when (node.type) {
        MarkdownElementTypes.STRONG -> {
            val marks = extractWrappingDelimiterMarks(source, node, MarkdownTokenTypes.EMPH, allowed = STRONG_DELIMITERS)
            if (marks != null) {
                spans += LiveMarkdownSpan.Inline(LiveMarkdownInlineStyle.Strong, from, to, marks)
                visitLiveMarkdownChildrenInRange(source, node, marks[0].to, marks[1].from, inQuote, spans)
                return
            }
        }
        MarkdownElementTypes.EMPH -> {
            val marks = extractWrappingDelimiterMarks(source, node, MarkdownTokenTypes.EMPH, allowed = EMPH_DELIMITERS)
            if (marks != null) {
                spans += LiveMarkdownSpan.Inline(LiveMarkdownInlineStyle.Emphasis, from, to, marks)
                visitLiveMarkdownChildrenInRange(source, node, marks[0].to, marks[1].from, inQuote, spans)
                return
            }
        }
        GFMElementTypes.STRIKETHROUGH -> {
            val marks = extractWrappingDelimiterMarks(source, node, GFMTokenTypes.TILDE, allowed = STRIKE_DELIMITERS)
            if (marks != null) {
                spans += LiveMarkdownSpan.Inline(LiveMarkdownInlineStyle.Delete, from, to, marks)
                visitLiveMarkdownChildrenInRange(source, node, marks[0].to, marks[1].from, inQuote, spans)
                return
            }
        }
        MarkdownElementTypes.CODE_SPAN -> {
            val marks = extractCodeSpanMarks(source, node)
            if (marks != null) {
                spans += LiveMarkdownSpan.Inline(LiveMarkdownInlineStyle.InlineCode, from, to, marks)
            }
            return
        }
        MarkdownElementTypes.INLINE_LINK -> {
            val extracted = extractSafeInlineLink(source, node)
            if (extracted != null) {
                spans += LiveMarkdownSpan.Inline(LiveMarkdownInlineStyle.Link, from, to, extracted.marks)
                // Recurse only into link label children, never destination/title URLs.
                visitLiveMarkdownChildrenInRange(
                    source = source,
                    parent = extracted.linkTextNode,
                    innerFrom = extracted.labelInnerFrom,
                    innerTo = extracted.labelInnerTo,
                    inQuote = inQuote,
                    spans = spans,
                )
            }
            return
        }
        MarkdownElementTypes.ATX_1,
        MarkdownElementTypes.ATX_2,
        MarkdownElementTypes.ATX_3,
        MarkdownElementTypes.ATX_4,
        MarkdownElementTypes.ATX_5,
        MarkdownElementTypes.ATX_6 -> {
            val depth = atxHeadingDepth(node.type)
            val firstLineEnd = liveMarkdownLineEnd(source, from)
            val rawLine = source.substring(from, firstLineEnd)
            val leadingIndent = rawLine.indexOfFirst { it != ' ' && it != '\t' }.let { if (it < 0) rawLine.length else it }
            val markerStart = from + leadingIndent
            val match = ATX_HEADING_MARK_REGEX.find(source.substring(markerStart, firstLineEnd))
            if (match != null && match.value.trimEnd().length == depth) {
                spans += LiveMarkdownSpan.Heading(
                    depth = depth,
                    from = markerStart,
                    to = to,
                    mark = LiveMarkdownSourceRange(markerStart, markerStart + match.value.length),
                )
            }
        }
        MarkdownElementTypes.BLOCK_QUOTE -> {
            if (!inQuote) {
                // A code fence inside a quote carries quote markers on its lines: leave whole quote as source.
                if (astContainsCodeFence(node)) return
                var cursor = liveMarkdownLineStart(source, from)
                while (cursor < to) {
                    val end = liveMarkdownLineEnd(source, cursor)
                    val match = QUOTE_PREFIX_REGEX.find(source.substring(cursor, end))
                    if (match != null && match.value.isNotEmpty()) {
                        spans += LiveMarkdownSpan.QuoteLine(
                            from = cursor,
                            to = end,
                            mark = LiveMarkdownSourceRange(cursor, cursor + match.value.length),
                        )
                    }
                    if (end >= source.length) break
                    cursor = end + 1
                }
            }
            node.children.forEach { child ->
                visitLiveMarkdownNode(source, child, listContext = null, inQuote = true, listItemIndex = 0, spans = spans)
            }
            return
        }
        MarkdownElementTypes.ORDERED_LIST,
        MarkdownElementTypes.UNORDERED_LIST -> {
            val ordered = node.type == MarkdownElementTypes.ORDERED_LIST
            val startNumber = if (ordered) parseOrderedListStart(source, node) else 1
            val ctx = ListContext(ordered = ordered, start = startNumber)
            var itemIdx = 0
            node.children.forEach { child ->
                if (child.type == MarkdownElementTypes.LIST_ITEM) {
                    visitLiveMarkdownNode(source, child, listContext = ctx, inQuote = inQuote, listItemIndex = itemIdx++, spans = spans)
                } else {
                    visitLiveMarkdownNode(source, child, listContext = null, inQuote = inQuote, listItemIndex = 0, spans = spans)
                }
            }
            return
        }
        MarkdownElementTypes.LIST_ITEM -> {
            if (listContext != null && !listItemHasTaskCheckbox(node)) {
                val firstLineEnd = liveMarkdownLineEnd(source, from)
                val rawLine = source.substring(from, firstLineEnd)
                val leadingIndent =
                    rawLine.indexOfFirst { it != ' ' && it != '\t' }.let { if (it < 0) rawLine.length else it }
                val markerStart = from + leadingIndent
                val match = LIST_ITEM_MARKER_REGEX.find(source.substring(markerStart, firstLineEnd))
                if (match != null) {
                    val token = match.groupValues[1]
                    val isOrderedMarker = token.any { it.isDigit() }
                    if (isOrderedMarker == listContext.ordered) {
                        spans += LiveMarkdownSpan.ListMarker(
                            ordered = isOrderedMarker,
                            number = listContext.start + listItemIndex,
                            from = markerStart,
                            to = to,
                            mark = LiveMarkdownSourceRange(markerStart, markerStart + match.value.length),
                        )
                    }
                }
            }
        }
        MarkdownElementTypes.CODE_FENCE -> {
            val firstLineEnd = liveMarkdownLineEnd(source, from)
            val openMatch = CODE_FENCE_OPEN_REGEX.find(source.substring(from, firstLineEnd))
            if (openMatch != null) {
                val fenceToken = openMatch.groupValues[1]
                val fenceChar = fenceToken.first()
                val fences = mutableListOf(LiveMarkdownSourceRange(from, firstLineEnd))
                val effectiveTo = trimTrailingNewlines(source, from, to)
                val lastLineStart = liveMarkdownLineStart(source, effectiveTo)
                if (lastLineStart > from) {
                    val lastLine = source.substring(lastLineStart, effectiveTo)
                    if (isClosingFenceLine(lastLine, fenceChar, fenceToken.length)) {
                        fences += LiveMarkdownSourceRange(lastLineStart, effectiveTo)
                    }
                }
                spans += LiveMarkdownSpan.CodeBlock(from = from, to = effectiveTo, fences = fences)
            }
            return
        }
        // Constructs the message renderer draws differently or leaves outside live preview: stay source.
        MarkdownElementTypes.CODE_BLOCK,
        MarkdownElementTypes.SETEXT_1,
        MarkdownElementTypes.SETEXT_2,
        MarkdownElementTypes.HTML_BLOCK,
        MarkdownElementTypes.IMAGE,
        MarkdownElementTypes.AUTOLINK,
        MarkdownElementTypes.FULL_REFERENCE_LINK,
        MarkdownElementTypes.SHORT_REFERENCE_LINK,
        MarkdownTokenTypes.HTML_TAG,
        MarkdownTokenTypes.HORIZONTAL_RULE,
        GFMElementTypes.TABLE,
        GFMElementTypes.INLINE_MATH,
        GFMElementTypes.BLOCK_MATH -> return
    }

    node.children.forEach { child ->
        visitLiveMarkdownNode(source, child, listContext = null, inQuote = inQuote, listItemIndex = 0, spans = spans)
    }
}

private fun visitLiveMarkdownChildrenInRange(
    source: String,
    parent: ASTNode,
    innerFrom: Int,
    innerTo: Int,
    inQuote: Boolean,
    spans: MutableList<LiveMarkdownSpan>,
) {
    parent.children.forEach { child ->
        if (child.startOffset >= innerFrom && child.endOffset <= innerTo) {
            visitLiveMarkdownNode(source, child, listContext = null, inQuote = inQuote, listItemIndex = 0, spans = spans)
        }
    }
}

private data class ListContext(
    val ordered: Boolean,
    val start: Int,
)

private data class ExtractedInlineLink(
    val marks: List<LiveMarkdownSourceRange>,
    val linkTextNode: ASTNode,
    val labelInnerFrom: Int,
    val labelInnerTo: Int,
)

private val STRONG_DELIMITERS = setOf("**", "__")
private val EMPH_DELIMITERS = setOf("*", "_")
private val STRIKE_DELIMITERS = setOf("~~", "~")
private val SAFE_URL_SCHEMES = setOf("http", "https", "mailto")
private val URL_SCHEME_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")
private val ATX_HEADING_MARK_REGEX = Regex("^#{1,6}(?:[ \\t]+|$)")
private val QUOTE_PREFIX_REGEX = Regex("^(?: {0,3}>[ \\t]?)+")
private val LIST_ITEM_MARKER_REGEX = Regex("^([*+-]|\\d{1,9}[.)])(?:[ \\t]+|$)")
private val CODE_FENCE_OPEN_REGEX = Regex("^ {0,3}(`{3,}|~{3,})")

internal fun isLiveMarkdownSafeUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    val scheme = URL_SCHEME_REGEX.find(trimmed)?.groupValues?.get(1)?.lowercase()
    return scheme == null || scheme in SAFE_URL_SCHEMES
}

private fun extractWrappingDelimiterMarks(
    source: String,
    node: ASTNode,
    delimiterTokenType: org.intellij.markdown.IElementType,
    allowed: Set<String>,
): List<LiveMarkdownSourceRange>? {
    val children = node.children
    if (children.size < 3) return null
    var openEnd = node.startOffset
    var leftIndex = 0
    while (leftIndex < children.size && children[leftIndex].type == delimiterTokenType) {
        if (children[leftIndex].startOffset != openEnd) break
        openEnd = children[leftIndex].endOffset
        leftIndex++
    }
    var closeStart = node.endOffset
    var rightIndex = children.lastIndex
    while (rightIndex >= leftIndex && children[rightIndex].type == delimiterTokenType) {
        if (children[rightIndex].endOffset != closeStart) break
        closeStart = children[rightIndex].startOffset
        rightIndex--
    }
    if (openEnd <= node.startOffset || closeStart >= node.endOffset || openEnd >= closeStart) return null
    val openText = source.substring(node.startOffset, openEnd)
    val closeText = source.substring(closeStart, node.endOffset)
    if (openText != closeText || openText !in allowed) return null
    return listOf(
        LiveMarkdownSourceRange(node.startOffset, openEnd),
        LiveMarkdownSourceRange(closeStart, node.endOffset),
    )
}

private fun extractCodeSpanMarks(source: String, node: ASTNode): List<LiveMarkdownSourceRange>? {
    val children = node.children
    if (children.size < 2) return null
    val first = children.first()
    val last = children.last()
    if (first.type != MarkdownTokenTypes.BACKTICK || last.type != MarkdownTokenTypes.BACKTICK) return null
    val openTicks = first.endOffset - first.startOffset
    val closeTicks = last.endOffset - last.startOffset
    if (openTicks <= 0 || openTicks != closeTicks) return null
    var innerFrom = first.endOffset
    var innerTo = last.startOffset
    if (innerFrom > innerTo) return null
    val rawInner = source.substring(innerFrom, innerTo)
    // A code span across lines renders line breaks as spaces: keep as source.
    if (rawInner.contains('\n') || rawInner.contains('\r')) return null
    if (rawInner.length > 2 && rawInner.startsWith(' ') && rawInner.endsWith(' ') && rawInner.isNotBlank()) {
        innerFrom += 1
        innerTo -= 1
    }
    return listOf(
        LiveMarkdownSourceRange(node.startOffset, innerFrom),
        LiveMarkdownSourceRange(innerTo, node.endOffset),
    )
}

private fun extractSafeInlineLink(source: String, node: ASTNode): ExtractedInlineLink? {
    val linkText = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT } ?: return null
    val destNode = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_DESTINATION }
    if (linkText.startOffset != node.startOffset) return null
    if (linkText.endOffset - linkText.startOffset < 2) return null
    if (source[linkText.startOffset] != '[' || source[linkText.endOffset - 1] != ']') return null
    val rawDest = destNode?.let { source.substring(it.startOffset, it.endOffset) }.orEmpty()
    val cleanedDest =
        if (rawDest.startsWith('<') && rawDest.endsWith('>') && rawDest.length >= 2) {
            rawDest.substring(1, rawDest.length - 1)
        } else {
            rawDest
        }
    if (!isLiveMarkdownSafeUrl(cleanedDest)) return null
    val suffix = source.substring(linkText.endOffset, node.endOffset)
    if (!suffix.startsWith('(') || !suffix.endsWith(')') || suffix.contains('\n') || suffix.contains('\r')) {
        return null
    }
    val openMark = LiveMarkdownSourceRange(node.startOffset, linkText.startOffset + 1)
    val closeMark = LiveMarkdownSourceRange(linkText.endOffset - 1, node.endOffset)
    if (openMark.to >= closeMark.from) return null
    return ExtractedInlineLink(
        marks = listOf(openMark, closeMark),
        linkTextNode = linkText,
        labelInnerFrom = openMark.to,
        labelInnerTo = closeMark.from,
    )
}

private fun atxHeadingDepth(type: org.intellij.markdown.IElementType): Int =
    when (type) {
        MarkdownElementTypes.ATX_1 -> 1
        MarkdownElementTypes.ATX_2 -> 2
        MarkdownElementTypes.ATX_3 -> 3
        MarkdownElementTypes.ATX_4 -> 4
        MarkdownElementTypes.ATX_5 -> 5
        else -> 6
    }

private fun astContainsCodeFence(node: ASTNode): Boolean {
    if (node.type == MarkdownElementTypes.CODE_FENCE) return true
    return node.children.any(::astContainsCodeFence)
}

private fun listItemHasTaskCheckbox(node: ASTNode): Boolean =
    node.children.any { it.type == GFMTokenTypes.CHECK_BOX }

private fun parseOrderedListStart(source: String, listNode: ASTNode): Int {
    val firstItem = listNode.children.firstOrNull { it.type == MarkdownElementTypes.LIST_ITEM } ?: return 1
    val numToken = firstItem.children.firstOrNull { it.type == MarkdownTokenTypes.LIST_NUMBER } ?: return 1
    val raw = source.substring(numToken.startOffset, numToken.endOffset).trimStart()
    return raw.takeWhile { it.isDigit() }.toIntOrNull() ?: 1
}

private fun isClosingFenceLine(line: String, fenceChar: Char, minLength: Int): Boolean {
    var i = 0
    var leadingSpaces = 0
    while (i < line.length && line[i] == ' ' && leadingSpaces < 3) {
        i++
        leadingSpaces++
    }
    var count = 0
    while (i < line.length && line[i] == fenceChar) {
        i++
        count++
    }
    if (count < minLength) return false
    while (i < line.length) {
        if (line[i] != ' ' && line[i] != '\t') return false
        i++
    }
    return true
}

private fun trimTrailingNewlines(source: String, min: Int, end: Int): Int {
    var cursor = end
    while (cursor > min && (source[cursor - 1] == '\n' || source[cursor - 1] == '\r')) {
        cursor--
    }
    return cursor
}

internal fun liveMarkdownLineStart(source: String, at: Int): Int {
    val clamped = at.coerceIn(0, source.length)
    return if (clamped == 0) 0 else source.lastIndexOf('\n', clamped - 1) + 1
}

internal fun liveMarkdownLineEnd(source: String, at: Int): Int {
    val clamped = at.coerceIn(0, source.length)
    val end = source.indexOf('\n', clamped)
    return if (end < 0) source.length else end
}

/**
 * Finds exact UTF-16 source ranges for picked structured mentions (`@handle`) in [source],
 * skipping fenced code blocks, inline code spans, block-quote lines, markdown links, escaped refs,
 * and bare URLs (1:1 with web `structuredRaftMentionRanges` and [composerStructuredMentionStillAppears]).
 */
@OptIn(RaftCoreInternalApi::class)
internal fun composerStructuredMentionRanges(
    source: String,
    mentionNames: Collection<String>,
): List<LiveMarkdownSourceRange> {
    if (source.isEmpty() || mentionNames.isEmpty()) return emptyList()
    val handles =
        mentionNames
            .asSequence()
            .map { it.trim().removePrefix("@") }
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedByDescending { it.length }
            .toList()
    if (handles.isEmpty()) return emptyList()

    val masked = maskNonMentionProsePreservingOffsets(source)
    val found = mutableListOf<LiveMarkdownSourceRange>()
    for (handle in handles) {
        val token = "@$handle"
        var from = 0
        while (true) {
            val at = masked.indexOf(token, from)
            if (at < 0) break
            val end = at + token.length
            val validStart =
                at == 0 ||
                    masked[at - 1].let { ch ->
                        ch !in 'a'..'z' && ch !in 'A'..'Z' && ch !in '0'..'9'
                    }
            val validEnd =
                end >= masked.length ||
                    run {
                        val next = masked.raftCodePointAtCompat(end)
                        !next.isRaftHandleCodePoint() || next.isLiveMarkdownCjkSuffixStart()
                    }
            if (validStart && validEnd) {
                found += LiveMarkdownSourceRange(at, end)
            }
            from = at + 1
        }
    }
    if (found.size <= 1) return found
    found.sortWith(compareBy<LiveMarkdownSourceRange> { it.from }.thenByDescending { it.to })
    val deduped = mutableListOf<LiveMarkdownSourceRange>()
    var lastEnd = -1
    for (range in found) {
        if (range.from < lastEnd) continue
        deduped += range
        lastEnd = range.to
    }
    return deduped
}

private val MASK_MARKDOWN_LINK_REGEX = Regex("""\[[^\]\n]*\]\([^)\n]*\)""")
private val MASK_ESCAPED_USER_REF_REGEX = Regex("""\\<@[^>\s]+>""")
private val MASK_BARE_URL_REGEX = Regex("""https?://[^\s<>]+""")

/** Replaces non-mention zones with spaces of identical length so UTF-16 indices stay exact. */
private fun maskNonMentionProsePreservingOffsets(source: String): String {
    val chars = source.toCharArray()
    fun blank(from: Int, to: Int) {
        for (i in from.coerceAtLeast(0) until to.coerceAtMost(chars.size)) {
            if (chars[i] != '\n') chars[i] = ' '
        }
    }

    // 1. Mask fenced code blocks and block-quote lines.
    var lineStart = 0
    var activeFence: String? = null
    while (lineStart <= source.length) {
        val lineEnd = liveMarkdownLineEnd(source, lineStart)
        val line = source.substring(lineStart, lineEnd)
        val trimmed = line.trimStart()
        if (activeFence == null) {
            val opener =
                when {
                    trimmed.startsWith("```") -> trimmed.takeWhile { it == '`' }
                    trimmed.startsWith("~~~") -> trimmed.takeWhile { it == '~' }
                    else -> null
                }
            if (opener != null) {
                activeFence = opener
                blank(lineStart, lineEnd)
            } else if (trimmed.startsWith(">")) {
                blank(lineStart, lineEnd)
            } else {
                // 2. Mask inline backtick code spans on this line.
                var i = lineStart
                while (i < lineEnd) {
                    if (chars[i] == '`') {
                        var ticks = 0
                        while (i + ticks < lineEnd && chars[i + ticks] == '`') ticks++
                        val close = findMatchingBacktickRun(source, i + ticks, lineEnd, ticks)
                        if (close >= 0) {
                            blank(i, close + ticks)
                            i = close + ticks
                            continue
                        }
                        i += ticks
                    } else {
                        i++
                    }
                }
            }
        } else {
            blank(lineStart, lineEnd)
            if (trimmed.startsWith(activeFence) && trimmed.all { it == activeFence.first() || it == ' ' || it == '\t' }) {
                activeFence = null
            }
        }
        if (lineEnd >= source.length) break
        lineStart = lineEnd + 1
    }

    // 3. Mask markdown links, escaped user refs, and bare URLs on the remaining text.
    val snapshot = chars.concatToString()
    for (regex in listOf(MASK_MARKDOWN_LINK_REGEX, MASK_ESCAPED_USER_REF_REGEX, MASK_BARE_URL_REGEX)) {
        for (match in regex.findAll(snapshot)) {
            blank(match.range.first, match.range.last + 1)
        }
    }
    return chars.concatToString()
}

private fun findMatchingBacktickRun(source: String, start: Int, limit: Int, ticks: Int): Int {
    var i = start
    while (i < limit) {
        if (source[i] == '`') {
            var count = 0
            while (i + count < limit && source[i + count] == '`') count++
            if (count == ticks) return i
            i += count
        } else {
            i++
        }
    }
    return -1
}

private fun Int.isLiveMarkdownCjkSuffixStart(): Boolean =
    this in 0x2E80..0x2FDF || this == 0x3005 || this == 0x3007 || this in 0x3021..0x3029 || this in 0x3038..0x303B ||
        this in 0x3400..0x4DBF || this in 0x4E00..0x9FFF || this in 0xF900..0xFAFF || this in 0x20000..0x323AF ||
        this in 0x3041..0x309F || this in 0x30A0..0x30FF || this in 0x31F0..0x31FF || this in 0xFF66..0xFF9F ||
        this in 0x1100..0x11FF || this in 0x3130..0x318F || this in 0xA960..0xA97F || this in 0xAC00..0xD7FF ||
        this in 0xFFA0..0xFFDC
